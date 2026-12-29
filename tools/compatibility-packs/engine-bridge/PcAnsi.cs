using System;
using System.Text;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Encoding.Default. On a PC that is the code page of its country: a Japanese game reads its scripts with it and means
    /// Shift-JIS, a Chinese one GBK. A phone only knows UTF-8, so the text itself has to say what it is: what is correct
    /// UTF-8 is UTF-8, everything else is one of the old ones. Written is always UTF-8, which reads back right.
    /// </summary>
    public sealed class PcAnsi : Encoding
    {
        public static readonly PcAnsi One = new PcAnsi();
        static readonly Encoding utf8 = new UTF8Encoding(false);

        public override string WebName => "utf-8";
        public override string BodyName => "utf-8";
        public override string HeaderName => "utf-8";
        public override string EncodingName => "Unicode (UTF-8)";
        public override int CodePage => 65001;
        public override byte[] GetPreamble() => new byte[0];
        public override int GetByteCount(char[] chars, int index, int count) => utf8.GetByteCount(chars, index, count);
        public override int GetBytes(char[] chars, int from, int count, byte[] bytes, int to) => utf8.GetBytes(chars, from, count, bytes, to);
        public override int GetMaxByteCount(int charCount) => utf8.GetMaxByteCount(charCount);
        public override int GetMaxCharCount(int byteCount) => byteCount + 2;
        public override int GetCharCount(byte[] bytes, int index, int count) => (Which(bytes, index, count, false) ?? utf8).GetCharCount(bytes, index, count);
        public override int GetChars(byte[] bytes, int from, int count, char[] chars, int to) => (Which(bytes, from, count, false) ?? utf8).GetChars(bytes, from, count, chars, to);
        public override Encoder GetEncoder() => utf8.GetEncoder();
        public override Decoder GetDecoder() => new Reader();

        /// <summary>A file comes in pieces; the first one with more than ASCII in it decides.</summary>
        sealed class Reader : Decoder
        {
            Decoder found;
            public override int GetCharCount(byte[] bytes, int index, int count) => GetCharCount(bytes, index, count, false);
            public override int GetCharCount(byte[] bytes, int index, int count, bool flush) =>
                found != null ? found.GetCharCount(bytes, index, count, flush) : Which(bytes, index, count, !flush) is Encoding e ? e.GetDecoder().GetCharCount(bytes, index, count, flush) : count;
            public override int GetChars(byte[] bytes, int from, int count, char[] chars, int to) => GetChars(bytes, from, count, chars, to, false);
            public override int GetChars(byte[] bytes, int from, int count, char[] chars, int to, bool flush)
            {
                if (found == null) found = Which(bytes, from, count, !flush)?.GetDecoder();
                if (found != null) return found.GetChars(bytes, from, count, chars, to, flush);
                for (int i = 0; i < count; i++) chars[to + i] = (char)bytes[from + i];
                return count;
            }
            public override void Reset() => found = null;
        }

        /// <summary>null: nothing but ASCII. [more]: the text goes on, so its last letter may be cut.</summary>
        static Encoding Which(byte[] b, int from, int count, bool more)
        {
            int end = from + count, i = from; while (i < end && b[i] < 128) i++;
            if (i == end) return null;
            if (Unicode8(b, i, end, more)) return utf8;
            int page = Old(b, i, end, more);
            try { return GetEncoding(page); } catch (Exception e) when (e is ArgumentException || e is NotSupportedException) { return utf8; }
        }

        static bool Unicode8(byte[] b, int i, int end, bool more)
        {
            while (i < end)
            {
                int c = b[i++]; if (c < 0x80) continue;
                int rest = c >= 0xC2 && c < 0xE0 ? 1 : c >= 0xE0 && c < 0xF0 ? 2 : c >= 0xF0 && c < 0xF5 ? 3 : 0; if (rest == 0) return false;
                for (int k = 0; k < rest; k++)
                {
                    if (i == end) return more;
                    int d = b[i++]; if (d < 0x80 || d > 0xBF) return false;
                    if (k == 0 && (c == 0xE0 && d < 0xA0 || c == 0xED && d > 0x9F || c == 0xF0 && d < 0x90 || c == 0xF4 && d > 0x8F)) return false;
                }
            }
            return true;
        }

        /// <summary>932 Japanese, 936 Chinese, 949 Korean, 1252 western: whichever the pairs of bytes fit.</summary>
        static int Old(byte[] b, int start, int end, bool more)
        {
            bool japanese = true, pairs = true; int kana = 0, hangul = 0, others = 0, all = 0, together = 0;
            for (int i = start; i < end; i++)
            {
                int c = b[i]; if (c < 0x80 || c >= 0xA1 && c <= 0xDF) continue;
                if (c == 0x80 || c == 0xA0 || c > 0xFC) { japanese = false; break; }
                if (++i == end) { japanese = more; break; }
                int d = b[i]; if (d < 0x40 || d == 0x7F || d > 0xFC) { japanese = false; break; }
                if (c == 0x82 && d >= 0x9F && d <= 0xF1 || c == 0x83 && d >= 0x40 && d <= 0x96 || c == 0x81 && (d == 0x41 || d == 0x42 || d == 0x75 || d == 0x76 || d == 0x63)) kana++;
            }
            for (int i = start; i < end; i++)
            {
                int c = b[i]; if (c < 0x80) continue;
                if (c == 0x80 || c == 0xFF) { pairs = false; break; }
                if (++i == end) { pairs = more; break; }
                int d = b[i]; if (d < 0x40 || d == 0x7F || d == 0xFF) { pairs = false; break; }
                all++; if (d >= 0x80) together++;
                if (c >= 0xB0 && c <= 0xC8 && d >= 0xA1) hangul++; else if (c < 0xA1 || c > 0xA3) others++;
            }
            if (japanese && kana > 0) return 932;
            if (pairs && together * 2 > all) return   // "Grüße" has a pair as well, but mostly single letters
                hangul >= 4 && others * 20 <= hangul ? 949 : 936;
            return japanese && together * 2 > all ? 932 : 1252;
        }
    }
}
