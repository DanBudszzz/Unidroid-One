using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;

namespace Unidroid
{
    /// <summary>Bounded, versioned session records, suitable for humans and diagnostic tools.</summary>
    public static class UnidroidDiagnostics
    {
        [Serializable] class Event
        {
            public int schemaVersion = 1, count;
            public string utc, kind, phase, category, message, stack;
        }
        static readonly object sync = new object();
        static readonly Dictionary<string, int> repeats = new Dictionary<string, int>();
        static StreamWriter writer;
        static string directory, phase = "bootstrap";
        static long bytes;
        static int overflow;
        public static void Begin(string root)
        {
            lock (sync)
            {
                if (directory == root) return;
                writer?.Dispose(); repeats.Clear(); bytes = 0; overflow = 0; directory = root;
                var sessions = Path.Combine(root, "diagnostics"); Directory.CreateDirectory(sessions);
                var session = Path.Combine(sessions, DateTime.UtcNow.ToString("yyyyMMddTHHmmssfff") + "-" + Guid.NewGuid().ToString("N").Substring(0, 6));
                Directory.CreateDirectory(session);
                writer = new StreamWriter(Path.Combine(session, "events.jsonl"), false) { AutoFlush = true };
                foreach (var old in Directory.GetDirectories(sessions).OrderByDescending(p => p, StringComparer.Ordinal).Skip(5))
                    try { Directory.Delete(old, true); } catch { }
                Write(new Event { kind = "session", message = "Unity " + Application.unityVersion + "; build " + Application.buildGUID + "; " + SystemInfo.deviceModel });
            }
        }
        public static void Phase(string name, string details = "")
        { lock (sync) { phase = name; Write(new Event { kind = "phase", message = details }); } }
        public static bool Log(string message, string stack, LogType type)
        {
            lock (sync)
            {
                bool error = type == LogType.Exception || type == LogType.Error || type == LogType.Assert;
                message = message ?? ""; stack = stack ?? "";
                if (message.Length > 4096) message = message.Substring(0, 4096);
                if (stack.Length > 8192) stack = stack.Substring(0, 8192);
                var key = message + "\n" + stack; int count = 1;
                if (error)
                {
                    if (!repeats.ContainsKey(key) && repeats.Count >= 256)
                    {
                        if (overflow < int.MaxValue) overflow++;
                        if ((overflow & (overflow - 1)) == 0)
                            Write(new Event { kind = "error_overflow", count = overflow, message = "Distinct error limit reached" });
                        return false;
                    }
                    repeats.TryGetValue(key, out count); if (count < int.MaxValue) count++; repeats[key] = count;
                    // First error plus exponentially spaced updates preserves the
                    // stack and multiplicity without flooding either output file.
                    if ((count & (count - 1)) != 0) return false;
                }
                Write(new Event { kind = error ? "error" : "log", category = Category(message), message = message, stack = stack, count = count });
                return true;
            }
        }
        public static void FlushCounts()
        {
            lock (sync) foreach (var item in repeats)
            {
                var at = item.Key.IndexOf('\n');
                Write(new Event { kind = "error_total", category = Category(item.Key), message = at < 0 ? item.Key : item.Key.Substring(0, at), count = item.Value });
            }
        }
        static string Category(string message)
        {
            if (message.Contains("Encoding 932") || message.Contains("CP932")) return "encoding.cp932";
            if (message.Contains("Invalid framework type scope") || (message.Contains("System.Object") && message.Contains("UnityEngine.CoreModule"))) return "type.framework-scope";
            if (message.Contains("DllNotFound") || message.Contains("EntryPointNotFound")) return "native.library";
            if (message.Contains("bundle layout") || message.Contains("scene layout")) return "bundle.layout";
            if (message.Contains("NullReferenceException")) return "null_reference";
            return "runtime";
        }
        static void Write(Event item)
        {
            if (writer == null || bytes >= 4 * 1024 * 1024) return;
            item.utc = DateTime.UtcNow.ToString("o"); item.phase = phase;
            if (item.message != null && item.message.Length > 4096) item.message = item.message.Substring(0, 4096);
            if (item.stack != null && item.stack.Length > 8192) item.stack = item.stack.Substring(0, 8192);
            try { var text = JsonUtility.ToJson(item); writer.WriteLine(text); bytes += System.Text.Encoding.UTF8.GetByteCount(text) + 1; }
            catch { /* A storage failure must not recursively enter Unity logging. */ }
        }
    }
}
