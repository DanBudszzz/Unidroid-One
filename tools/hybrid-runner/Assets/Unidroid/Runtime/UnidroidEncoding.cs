#if UNIDROID_HYBRIDCLR
using System;
using System.Text;

namespace Unidroid
{
    /// <summary>Japanese PC games need CP932 before reading configuration/scripts.</summary>
    public static class UnidroidEncoding
    {
        static bool ready;

        public static void Initialize()
        {
            if (ready) return;
            // Direct references force the runner's CJK implementation into AOT.
            // Loading the game's I18N DLLs alone does not register it with Encoding.
            Encoding.RegisterProvider(new JapaneseProvider());
            var encoding = Encoding.GetEncoding(932);
            if (encoding.GetString(new byte[] { 0x93, 0xfa, 0x96, 0x7b, 0x8c, 0xea }) != "日本語")
                throw new InvalidOperationException("Runner CP932 self-test failed");
            ready = true;
        }

        sealed class JapaneseProvider : EncodingProvider
        {
            public override Encoding GetEncoding(int codepage) => codepage == 932 ? new I18N.CJK.CP932() : null;

            public override Encoding GetEncoding(string name)
            {
                if (name == null) return null;
                switch (name.ToLowerInvariant())
                {
                    case "shift_jis": case "shift-jis": case "sjis": case "ms_kanji":
                    case "windows-31j": case "cp932": case "ms932": case "932":
                        return GetEncoding(932);
                    default: return null;
                }
            }
        }
    }
}
#endif
