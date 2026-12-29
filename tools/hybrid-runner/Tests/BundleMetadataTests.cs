using System;
using System.IO;
using System.Linq;
using System.Text;

// Standalone regression tests: compile with UnidroidBundleMetadata.cs; no Unity license needed.
class BundleMetadataTests
{
    static void Check(bool value, string message) { if (!value) throw new Exception(message); }
    static byte[] Bytes(Action<BinaryWriter> write) { using(var s = new MemoryStream()) { using(var w = new BinaryWriter(s, Encoding.UTF8, true)) write(w); return s.ToArray(); } }
    static void Be32(BinaryWriter w, int n) { w.Write(new[] {(byte)(n >> 24), (byte)(n >> 16), (byte)(n >> 8), (byte)n}); }
    static void Be64(BinaryWriter w, long n) { Be32(w, (int)(n >> 32)); Be32(w, (int)n); }
    static void CStr(BinaryWriter w, string s) { w.Write(Encoding.UTF8.GetBytes(s)); w.Write((byte)0); }
    static void Align(BinaryWriter w, int n) { while(w.BaseStream.Position % n != 0) w.Write((byte)0); }
    static byte[] Entry(int format, int cid) { return Bytes(w => {
        w.Write(cid); w.Write((byte)0); w.Write((short)-1); w.Write(new byte[16]);
        w.Write(1); w.Write(0); w.Write(new byte[format >= 19 ? 32 : 24]);
        if(format >= 21) w.Write(0);
    }); }
    static byte[] Serialized(int format, bool missing = false) {
        int header = format >= 22 ? 48 : 20;
        var meta = Bytes(w => { CStr(w, "2021.3.29f1"); w.Write(13); w.Write((byte)1); w.Write(missing ? 1 : 2);
            w.Write(Entry(format, 150)); if(!missing) w.Write(Entry(format, 142)); });
        int data = (header + meta.Length + 15) / 16 * 16;
        return Bytes(w => { Be32(w, format >= 22 ? 0 : meta.Length); Be32(w, format >= 22 ? 0 : data); Be32(w, format); Be32(w, format >= 22 ? 0 : data); w.Write(0);
            if(format >= 22) { Be32(w, meta.Length); Be64(w, data); Be64(w, data); Be64(w, 0); }
            w.Write(meta); while(w.BaseStream.Length < data) w.Write((byte)0);
        });
    }
    static byte[] Bundle(byte[] file, int version = 7) {
        var info = Bytes(w => { w.Write(new byte[16]); Be32(w, 1); Be32(w, file.Length); Be32(w, file.Length); w.Write((short)0);
            Be32(w, 1); Be64(w, 0); Be64(w, file.Length); Be32(w, 4); CStr(w, "BuildPlayer-Empty.sharedAssets"); });
        var header = Bytes(w => { CStr(w, "UnityFS"); Be32(w, version); CStr(w, "5.x.x"); CStr(w, "2021.3.29f1"); Be64(w, 0); Be32(w, info.Length); Be32(w, info.Length); Be32(w, 0x40); if(version >= 7) Align(w, 16); });
        return header.Concat(info).Concat(file).ToArray();
    }
    static void Reject(Action action, string name) { try { action(); } catch(InvalidDataException) { return; } throw new Exception("Accepted " + name); }
    public static void Main() {
        foreach(var format in new[]{17, 19, 21, 22}) {
            var output = UnidroidBundleMetadata.ReadSceneHolder(Bundle(Serialized(format), format >= 22 ? 7 : 6), "2021.3.29f1");
            using(var r = new BinaryReader(new MemoryStream(output))) {
                Check(Encoding.ASCII.GetString(r.ReadBytes(4)) == "USH1", "magic"); Check(r.ReadInt32() == format, "format"); Check(r.ReadInt32() == 2, "count");
                foreach(var cid in new[]{150,142}) { Check(r.ReadInt32() == cid, "class"); var entry = r.ReadBytes(r.ReadInt32()); Check(entry.SequenceEqual(Entry(format,cid)), "tree bytes changed"); }
                Check(r.BaseStream.Position == output.Length, "trailing bytes");
            }
        }
        Reject(() => UnidroidBundleMetadata.ReadSceneHolder(Bundle(Serialized(22, true))), "missing AssetBundle tree");
        Reject(() => UnidroidBundleMetadata.ReadSceneHolder(Bundle(Serialized(22)), "2019.4.20f1"), "wrong Unity version");
        var truncated = Serialized(22).Take(28).ToArray();
        Reject(() => UnidroidBundleMetadata.ReadSceneHolder(Bundle(truncated)), "truncated extended header");
        var invalid = Serialized(22); Array.Copy(BitConverter.GetBytes(-1), 0, invalid, 48 + 12 + 4 + 1, 4);
        Reject(() => UnidroidBundleMetadata.ReadSceneHolder(Bundle(invalid)), "negative type count");
        Console.WriteLine("PASS: formats 17/19/21/22, both required trees, missing tree, wrong Unity version, truncated header, malformed counts");
    }
}
