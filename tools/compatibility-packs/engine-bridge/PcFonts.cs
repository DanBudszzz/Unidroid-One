using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// Fonts a game expects every Windows PC to have. The engine draws text of an unknown font in the phone's standard one,
    /// with all of its letters, but TextMeshPro gets nothing at all, and a typewriter or book face comes out as neither. So
    /// each name stands for the installed font that is closest: same kind, and for Han characters the right country's shapes.
    /// </summary>
    public static class PcFonts
    {
        static readonly string[] sans = { "Roboto", "Noto Sans", "Droid Sans" }, book = { "Noto Serif", "Droid Serif" }, typewriter = { "Droid Sans Mono", "Roboto Mono", "Noto Sans Mono", "Cutive Mono" };
        static string[] Han(string country, bool serif) => serif ? new[] { "Noto Serif CJK " + country, "Source Han Serif " + country, "Noto Sans CJK " + country, "Source Han Sans " + country } : new[] { "Noto Sans CJK " + country, "Source Han Sans " + country, "Droid Sans Fallback" };

        /// <summary>Windows' own fonts (names in lower case, without spaces) and what they are.</summary>
        static readonly Dictionary<string, string[]> known = Build(
            (Han("JP", false), "MS Gothic|MS PGothic|MS UI Gothic|ＭＳ ゴシック|ＭＳ Ｐゴシック|Meiryo|Meiryo UI|メイリオ|Yu Gothic|Yu Gothic UI|Yu Gothic Medium|游ゴシック|BIZ UDGothic|BIZ UDPGothic|HGGothicE|HGPGothicE|HGSGothicE|HGMaruGothicMPRO|HG丸ｺﾞｼｯｸM-PRO|Hiragino Kaku Gothic Pro|Hiragino Sans"),
            (Han("JP", true), "MS Mincho|MS PMincho|ＭＳ 明朝|ＭＳ Ｐ明朝|Yu Mincho|游明朝|BIZ UDMincho|BIZ UDPMincho|HGMinchoE|HG明朝E|UD Digi Kyokasho N-R|Hiragino Mincho Pro"),
            (Han("SC", false), "Microsoft YaHei|Microsoft YaHei UI|微软雅黑|SimHei|黑体|DengXian|等线|STHeiti|STXihei|PingFang SC|YouYuan|幼圆"),
            (Han("SC", true), "SimSun|NSimSun|宋体|新宋体|FangSong|仿宋|KaiTi|楷体|STSong|STKaiti|STFangsong|LiSu|隶书"),
            (Han("TC", false), "Microsoft JhengHei|Microsoft JhengHei UI|微軟正黑體|PingFang TC"),
            (Han("TC", true), "MingLiU|PMingLiU|細明體|新細明體|MingLiU_HKSCS|DFKai-SB|標楷體"),
            (Han("KR", false), "Malgun Gothic|맑은 고딕|Gulim|굴림|GulimChe|Dotum|돋움|DotumChe|NanumGothic"),
            (Han("KR", true), "Batang|바탕|BatangChe|Gungsuh|궁서"),
            (sans, "Arial|Arial Unicode MS|Arial Narrow|Arial Black|Helvetica|Verdana|Tahoma|Segoe UI|Segoe UI Semibold|Segoe UI Light|Calibri|Candara|Corbel|Trebuchet MS|Microsoft Sans Serif|MS Sans Serif|Franklin Gothic Medium|Century Gothic|Lucida Sans Unicode|Bahnschrift|Impact|Gill Sans MT"),
            (book, "Times New Roman|Times|Georgia|Cambria|Constantia|Garamond|Palatino Linotype|Book Antiqua|Bookman Old Style|Century|Sylfaen"),
            (typewriter, "Courier New|Courier|Consolas|Lucida Console|Cascadia Mono|Cascadia Code|Fixedsys|Terminal"),
            (new[] { "Coming Soon" }, "Comic Sans MS|Ink Free|Segoe Print"),
            (new[] { "Dancing Script" }, "Segoe Script|Brush Script MT|Lucida Handwriting|Monotype Corsiva"));
        static Dictionary<string, string[]> Build(params (string[] here, string names)[] all)
        {
            var d = new Dictionary<string, string[]>();
            foreach (var a in all) foreach (var n in a.names.Split('|')) d[Plain(n)] = a.here;
            return d;
        }
        /// <summary>What a list of fonts begins with on a PC; a game may look there before it asks for one.</summary>
        static readonly string[] everywhere = { "Arial", "Calibri", "Cambria", "Comic Sans MS", "Consolas", "Courier New", "Georgia", "Impact", "Lucida Console", "Malgun Gothic", "Meiryo", "Microsoft JhengHei", "Microsoft YaHei", "MS Gothic", "MS Mincho", "Segoe UI", "SimHei", "SimSun", "Tahoma", "Times New Roman", "Trebuchet MS", "Verdana", "Yu Gothic", "Yu Mincho" };

        static string[] installed; static HashSet<string> there; static readonly HashSet<string> told = new HashSet<string>();
        static string Plain(string n) => n.Replace(" ", "").Replace("　", "").ToLowerInvariant();
        static bool Has(string family)
        {
            if (there == null) there = new HashSet<string>(installed = Font.GetOSInstalledFontNames(), StringComparer.OrdinalIgnoreCase);
            return there.Contains(family);
        }

        /// <summary>Only the letters the engine really drew, without the empty rest of its list; see Defaults.Letters.</summary>
        public static void Drawn(ref UnityEngine.TextCore.Glyph[] list)
        {
            int n = list == null ? -1 : Array.IndexOf(list, null);
            if (n >= 0) { var real = new UnityEngine.TextCore.Glyph[n]; Array.Copy(list, real, n); list = real; }
        }

        /// <summary>The installed font for this name; the name itself where there's nothing to say about it.</summary>
        public static string Family(string name)
        {
            if (string.IsNullOrEmpty(name) || Has(name)) return name;
            var plain = Plain(name); var at = name;
            if (!known.TryGetValue(plain, out var like))
            {
                // "Meiryo Bold", "Arial Bold Italic"
                foreach (var ending in new[] { "regular", "bolditalic", "bold", "italic" }) if (plain.EndsWith(ending) && known.TryGetValue(plain.Substring(0, plain.Length - ending.Length), out like)) break;
                if (like == null) return name;
            }
            foreach (var f in like) if (Has(f)) { at = f; break; }
            if (at != name && told.Add(name)) Debug.Log("[Unidroid] engine bridge: font '" + name + "' is " + at + " here");
            return at;
        }

        public static Font CreateDynamicFontFromOSFont(string fontname, int size) => CreateDynamicFontFromOSFont(new[] { fontname }, size);
        public static Font CreateDynamicFontFromOSFont(string[] fontnames, int size)
        {
            var asked = (fontnames ?? new string[0]).Where(n => !string.IsNullOrEmpty(n)).ToArray();
            if (asked.Length == 0) return Font.CreateDynamicFontFromOSFont(fontnames, size);
            var here = asked.Select(Family).Where(Has).Distinct().ToArray();
            var font = Font.CreateDynamicFontFromOSFont(here.Length == 0 ? asked : here, size);
            font.name = asked[0];
            return font;
        }
        public static string[] GetOSInstalledFontNames() { Has(""); return installed.Union(everywhere).OrderBy(n => n, StringComparer.OrdinalIgnoreCase).ToArray(); }
    }
}
