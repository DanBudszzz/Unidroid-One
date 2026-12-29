using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Linq;
using System.Text.RegularExpressions;

namespace Unidroid
{
    /// <summary>Read overlays for prepared bundles. Unmapped paths and writes retain their original behavior.</summary>
    public static class UnidroidFiles
    {
        static readonly object sync = new object();
        static Dictionary<string, string> paths = new Dictionary<string, string>(StringComparer.Ordinal);
        static UnidroidEnv.Manifest indexed;
        internal static Dictionary<string, string> Mappings()
        {
            lock (sync)
            {
                if (indexed != UnidroidEnv.M)
                {
                    var next = new Dictionary<string, string>(StringComparer.Ordinal);
                    foreach (var mapping in UnidroidEnv.M?.pathOverrides ?? new List<UnidroidEnv.PathOverride>())
                        next[Path.GetFullPath(mapping.source)] = mapping.destination;
                    paths = next; indexed = UnidroidEnv.M;
                }
                return paths; // Replaced, never mutated after publication.
            }
        }
        public static string ReadPath(string path)
        {
            if (path == null || UnidroidEnv.M == null) return path;
            return Mappings().TryGetValue(Path.GetFullPath(path.Replace('\\', '/')), out var destination) ? destination : path;
        }
        public static bool Exists(string path)
        {
            try { return File.Exists(ReadPath(path)); }
            catch (ArgumentException) { return false; }
            catch (NotSupportedException) { return false; }
            catch (IOException) { return false; }
            catch (UnauthorizedAccessException) { return false; }
        }
        public static string ReadUrl(string url)
        {
            if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || !uri.IsFile || !string.IsNullOrEmpty(uri.Host)) return url;
            var mapped = ReadPath(uri.LocalPath);
            return mapped == uri.LocalPath ? url : new Uri(Path.GetFullPath(mapped)).AbsoluteUri;
        }
        public static byte[] ReadAllBytes(string path) => File.ReadAllBytes(ReadPath(path));
        public static string ReadAllText(string path) => File.ReadAllText(ReadPath(path));
        public static string ReadAllText(string path, Encoding encoding) => File.ReadAllText(ReadPath(path), encoding);
        public static string[] ReadAllLines(string path) => File.ReadAllLines(ReadPath(path));
        public static string[] ReadAllLines(string path, Encoding encoding) => File.ReadAllLines(ReadPath(path), encoding);
        public static FileStream OpenRead(string path) => File.OpenRead(ReadPath(path));
        public static FileStream Open(string path, FileMode mode) => new FileStream(path, mode);
        public static FileStream Open(string path, FileMode mode, FileAccess access) => new FileStream(access == FileAccess.Read ? ReadPath(path) : path, mode, access);
        public static FileStream Open(string path, FileMode mode, FileAccess access, FileShare share) => new FileStream(access == FileAccess.Read ? ReadPath(path) : path, mode, access, share);
        public static FileStream Create(string path, FileMode mode) => Open(path, mode);
        public static FileStream Create(string path, FileMode mode, FileAccess access) => Open(path, mode, access);
        public static FileStream Create(string path, FileMode mode, FileAccess access, FileShare share) => Open(path, mode, access, share);
        public static FileStream Create(string path, FileMode mode, FileAccess access, FileShare share, int size) => new FileStream(access == FileAccess.Read ? ReadPath(path) : path, mode, access, share, size);
        public static FileStream Create(string path, FileMode mode, FileAccess access, FileShare share, int size, bool async) => new FileStream(access == FileAccess.Read ? ReadPath(path) : path, mode, access, share, size, async);
        public static FileStream Create(string path, FileMode mode, FileAccess access, FileShare share, int size, FileOptions options) => new FileStream(access == FileAccess.Read ? ReadPath(path) : path, mode, access, share, size, options);
    }

    /// <summary>Expose prepared files under their logical game paths, including virtual parent directories.</summary>
    public static class UnidroidDirectories
    {
        static string Canonical(string path) => Path.GetFullPath(path).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
        public static bool Exists(string path)
        {
            if (Directory.Exists(path)) return true;
            if (string.IsNullOrEmpty(path)) return false;
            try { var prefix = Canonical(path); return UnidroidFiles.Mappings().Any(p => p.Key.StartsWith(prefix, StringComparison.Ordinal) && File.Exists(p.Value)); }
            catch (ArgumentException) { return false; }
            catch (NotSupportedException) { return false; }
            catch (IOException) { return false; }
            catch (UnauthorizedAccessException) { return false; }
        }
        static string[] Entries(string path, string pattern, SearchOption option, bool files, bool directories)
        {
            if (path == null) throw new ArgumentNullException(nameof(path));
            if (pattern == null) throw new ArgumentNullException(nameof(pattern));
            if (option != SearchOption.TopDirectoryOnly && option != SearchOption.AllDirectories) throw new ArgumentOutOfRangeException(nameof(option));
            if (pattern.IndexOfAny(new[] { '/', '\\', '\0' }) >= 0 || pattern == "..") throw new ArgumentException("Only filename search patterns are supported", nameof(pattern));
            var prefix = Canonical(path);
            if (!Exists(path)) throw new DirectoryNotFoundException(path);
            var found = new HashSet<string>(StringComparer.Ordinal);
            if (Directory.Exists(path))
            {
                if (files) foreach (var f in Directory.GetFiles(path, pattern, option)) found.Add(f);
                if (directories) foreach (var d in Directory.GetDirectories(path, pattern, option)) found.Add(d);
            }
            var glob = new Regex("^" + Regex.Escape(pattern == "*.*" ? "*" : pattern).Replace("\\*", ".*").Replace("\\?", ".") + "$", RegexOptions.CultureInvariant);
            foreach (var mapping in UnidroidFiles.Mappings())
            {
                if (!mapping.Key.StartsWith(prefix, StringComparison.Ordinal) || !File.Exists(mapping.Value)) continue;
                var relative = mapping.Key.Substring(prefix.Length);
                var parts = relative.Split(Path.DirectorySeparatorChar);
                if (files && (parts.Length == 1 || option == SearchOption.AllDirectories) && glob.IsMatch(parts.Last())) found.Add(Path.Combine(path, relative));
                if (directories)
                    for (int n = 1; n < parts.Length; n++)
                    {
                        if (n > 1 && option == SearchOption.TopDirectoryOnly) break;
                        if (glob.IsMatch(parts[n - 1])) found.Add(Path.Combine(path, string.Join(Path.DirectorySeparatorChar.ToString(), parts.Take(n))));
                    }
            }
            return found.OrderBy(p => p, StringComparer.Ordinal).ToArray();
        }
        public static string[] GetFiles(string path) => GetFiles(path, "*");
        public static string[] GetFiles(string path, string pattern) => GetFiles(path, pattern, SearchOption.TopDirectoryOnly);
        public static string[] GetFiles(string path, string pattern, SearchOption option) => Entries(path, pattern, option, true, false);
        public static IEnumerable<string> EnumerateFiles(string path) => GetFiles(path);
        public static IEnumerable<string> EnumerateFiles(string path, string pattern) => GetFiles(path, pattern);
        public static IEnumerable<string> EnumerateFiles(string path, string pattern, SearchOption option) => GetFiles(path, pattern, option);
        public static string[] GetDirectories(string path) => GetDirectories(path, "*");
        public static string[] GetDirectories(string path, string pattern) => GetDirectories(path, pattern, SearchOption.TopDirectoryOnly);
        public static string[] GetDirectories(string path, string pattern, SearchOption option) => Entries(path, pattern, option, false, true);
        public static IEnumerable<string> EnumerateDirectories(string path) => GetDirectories(path);
        public static IEnumerable<string> EnumerateDirectories(string path, string pattern) => GetDirectories(path, pattern);
        public static IEnumerable<string> EnumerateDirectories(string path, string pattern, SearchOption option) => GetDirectories(path, pattern, option);
        public static string[] GetFileSystemEntries(string path) => GetFileSystemEntries(path, "*");
        public static string[] GetFileSystemEntries(string path, string pattern) => GetFileSystemEntries(path, pattern, SearchOption.TopDirectoryOnly);
        public static string[] GetFileSystemEntries(string path, string pattern, SearchOption option) => Entries(path, pattern, option, true, true);
        public static IEnumerable<string> EnumerateFileSystemEntries(string path) => GetFileSystemEntries(path);
        public static IEnumerable<string> EnumerateFileSystemEntries(string path, string pattern) => GetFileSystemEntries(path, pattern);
        public static IEnumerable<string> EnumerateFileSystemEntries(string path, string pattern, SearchOption option) => GetFileSystemEntries(path, pattern, option);
    }
}
