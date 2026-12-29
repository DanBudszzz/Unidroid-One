using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;

// Pure metadata reader shared by the builder and its regression tests.
public static class UnidroidBundleMetadata
{
    static Reader Metadata(byte[] file, out int format, out long dataOffset)
    {
        var h = new Reader(file, 0) { BigEndian = true };
        long metadataSize = h.U32(), fileSize = h.U32(); format = h.I32(); dataOffset = h.U32();
        int endian = h.U8(); h.Bytes(3);
        if (format < 17 || format > 22) throw new InvalidDataException("Unsupported serialized format " + format);
        if (format >= 22) { metadataSize = h.U32(); fileSize = h.I64(); dataOffset = h.I64(); h.I64(); }
        if (endian != 0 || metadataSize < 0 || metadataSize > file.Length - h.Pos || fileSize != file.Length
            || dataOffset < h.Pos + metadataSize || dataOffset > fileSize)
            throw new InvalidDataException("Invalid serialized-file header");
        return new Reader(file, h.Pos);
    }

    public static byte[] ReadSceneHolder(byte[] bundle, string expectedUnityVersion = null)
    {
        foreach (var file in SerializedFiles(bundle))
        {
            var r = Metadata(file, out var format, out var dataOffset);
            var unity = r.CStr();
            if (expectedUnityVersion != null && unity != expectedUnityVersion)
                throw new InvalidDataException($"Scene template Unity version {unity} differs from {expectedUnityVersion}");
            r.I32(); bool tree = r.U8() != 0;
            if (!tree) continue;
            int count = r.I32();
            if (count < 0 || count > 100000) throw new InvalidDataException("Invalid serialized type count");
            var entries = new Dictionary<int, byte[]>();
            for (int i = 0; i < count; i++)
            {
                int start = r.Pos, cid = r.I32(); r.U8(); r.I16();
                if (cid == 114) r.Bytes(16);
                r.Bytes(16);
                int nodes = r.I32(), strings = r.I32();
                if (nodes < 0 || strings < 0) throw new InvalidDataException("Invalid type tree size");
                r.Bytes(checked(nodes * (format >= 19 ? 32 : 24) + strings));
                if (format >= 21) r.Bytes(checked(4 * r.I32()));
                if (cid == 150 || cid == 142)
                {
                    if (nodes == 0 || entries.ContainsKey(cid)) throw new InvalidDataException("Invalid scene holder type " + cid);
                    var entry = new byte[r.Pos - start]; Array.Copy(file, start, entry, 0, entry.Length); entries.Add(cid, entry);
                }
            }
            if (!entries.ContainsKey(150) || !entries.ContainsKey(142)) continue;
            using (var stream = new MemoryStream())
            using (var w = new BinaryWriter(stream))
            {
                w.Write(Encoding.ASCII.GetBytes("USH1")); w.Write(format); w.Write(2);
                foreach (var cid in new[] { 150, 142 }) { w.Write(cid); w.Write(entries[cid].Length); w.Write(entries[cid]); }
                return stream.ToArray();
            }
        }
        throw new InvalidDataException("Scene bundle is missing the PreloadData or AssetBundle type tree");
    }

    // ---------- reading the bundle back ----------

    /// <summary>scriptId hex -> (type hash hex, "assembly ns.class") for every MonoBehaviour type in the bundle.</summary>
    public static Dictionary<string, (string hash, string name)> ReadScriptTypes(byte[] bundle)
    {
        var result = new Dictionary<string, (string, string)>();
        foreach (var file in SerializedFiles(bundle))
        {
            var r = Metadata(file, out var format, out var dataOffset);
            r.CStr(); r.I32(); bool tree = r.U8() != 0;
            var types = new List<(int cid, int sidx, string sid, string hash)>();
            int nt = r.I32();
            for (int i = 0; i < nt; i++)
            {
                int cid = r.I32(); r.U8(); int sidx = r.I16();
                string sid = cid == 114 ? Hex(r.Bytes(16)) : null;
                string hash = Hex(r.Bytes(16));
                if (tree) { int n = r.I32(), sl = r.I32(); r.Pos += n * (format >= 19 ? 32 : 24) + sl; if (format >= 21) { int k = r.I32(); r.Pos += 4 * k; } }
                types.Add((cid, sidx, sid, hash));
            }
            var objs = new List<(long pid, long off, int ti)>();
            int no = r.I32();
            for (int i = 0; i < no; i++) { r.Align(); long pid = r.I64(); long st = format >= 22 ? r.I64() : r.U32(); r.U32(); int ti = r.I32(); objs.Add((pid, st, ti)); }
            var scripts = new List<(int fi, long pid)>();
            int ns = r.I32();
            for (int i = 0; i < ns; i++) { int fi = r.I32(); r.Align(); scripts.Add((fi, r.I64())); }
            var monoScripts = new Dictionary<long, string>();
            foreach (var o in objs.Where(o => types[o.ti].cid == 115))
            {
                var m = new Reader(file, checked((int)(dataOffset + o.off)));
                m.Str(); m.I32(); m.Bytes(16); var cls = m.Str(); var nsp = m.Str(); var asm = m.Str();
                monoScripts[o.pid] = $"{asm} {(nsp.Length > 0 ? nsp + "." : "")}{cls}";
            }
            foreach (var t in types.Where(t => t.cid == 114 && t.sid != null))
            {
                string name = "?";
                if (t.sidx >= 0 && t.sidx < scripts.Count && scripts[t.sidx].fi == 0) monoScripts.TryGetValue(scripts[t.sidx].pid, out name);
                result[t.sid] = (t.hash, name ?? "?");
            }
        }
        return result;
    }

    /// <summary>The serialized files inside an uncompressed UnityFS archive (block info may be LZ4).</summary>
    static IEnumerable<byte[]> SerializedFiles(byte[] b)
    {
        var r = new Reader(b, 0) { BigEndian = true };
        r.CStr(); uint ver = r.U32(); r.CStr(); r.CStr();
        r.I64(); int csz = r.I32(), usz = r.I32(); uint flags = r.U32();
        if (ver >= 7) r.Pos = (r.Pos + 15) & ~15;
        var info = new byte[csz]; Array.Copy(b, r.Pos, info, 0, csz); r.Pos += csz;
        int comp = (int)(flags & 0x3f);
        if (comp == 2 || comp == 3) info = Lz4(info, usz);
        else if (comp != 0) throw new Exception("block info compression " + comp);
        if ((flags & 0x200) != 0) r.Pos = (r.Pos + 15) & ~15;
        int dataStart = r.Pos;
        var bi = new Reader(info, 16) { BigEndian = true };
        int nb = bi.I32(); bi.Pos += nb * 10;
        int nn = bi.I32();
        for (int i = 0; i < nn; i++)
        {
            long off = bi.I64(), size = bi.I64(); uint fl = bi.U32(); bi.CStr();
            if ((fl & 4) == 0) continue;
            var f = new byte[size]; Array.Copy(b, dataStart + off, f, 0, size);
            yield return f;
        }
    }

    static byte[] Lz4(byte[] src, int n)
    {
        var o = new byte[n]; int i = 0, j = 0;
        while (i < src.Length)
        {
            int t = src[i++], l = t >> 4;
            if (l == 15) { int x; do { x = src[i++]; l += x; } while (x == 255); }
            Array.Copy(src, i, o, j, l); i += l; j += l;
            if (i >= src.Length) break;
            int off = src[i] | (src[i + 1] << 8); i += 2;
            int m = t & 15; if (m == 15) { int x; do { x = src[i++]; m += x; } while (x == 255); }
            m += 4;
            for (int k = 0; k < m; k++) { o[j] = o[j - off]; j++; }
        }
        return o;
    }

    static string Hex(byte[] b) => string.Concat(b.Select(x => x.ToString("x2")));

    class Reader
    {
        readonly byte[] b; public int Pos; public bool BigEndian;
        public Reader(byte[] b, int pos) { this.b = b; Pos = pos; }
        void Need(int n) { if (n < 0 || Pos < 0 || n > b.Length - Pos) throw new InvalidDataException($"Truncated bundle metadata at {Pos}, requested {n} bytes"); }
        byte[] Take(int n) { Need(n); var r = new byte[n]; Array.Copy(b, Pos, r, 0, n); Pos += n; if (BigEndian) Array.Reverse(r); return r; }
        public int U8() { Need(1); return b[Pos++]; }
        public int I16() => BitConverter.ToInt16(Take(2), 0);
        public int I32() => BitConverter.ToInt32(Take(4), 0);
        public uint U32() => BitConverter.ToUInt32(Take(4), 0);
        public long I64() => BitConverter.ToInt64(Take(8), 0);
        public byte[] Bytes(int n) { Need(n); var r = new byte[n]; Array.Copy(b, Pos, r, 0, n); Pos += n; return r; }
        public void Align() => Pos = (Pos + 3) & ~3;
        public string CStr() { Need(1); int e = Array.IndexOf(b, (byte)0, Pos); if (e < 0) throw new InvalidDataException("Unterminated metadata string"); var s = Encoding.UTF8.GetString(b, Pos, e - Pos); Pos = e + 1; return s; }
        public string Str() { int n = I32(); Need(n); var s = Encoding.UTF8.GetString(b, Pos, n); Pos += n; Align(); return s; }
    }
}
