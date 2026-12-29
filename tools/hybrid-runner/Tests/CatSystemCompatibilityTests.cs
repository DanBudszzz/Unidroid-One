using System;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Collections.Generic;
using Mono.Cecil;
using Unidroid;

// Takes a private Managed directory; no game DLLs are checked into the repository.
class CatSystemCompatibilityTests
{
    static void Check(bool ok, string message) { if (!ok) throw new Exception(message); }
    static void Main(string[] args)
    {
        var managed = Path.GetFullPath(args[0]);
        AppDomain.CurrentDomain.AssemblyResolve += (s, e) => {
            var path = Path.Combine(managed, new AssemblyName(e.Name).Name + ".dll");
            return File.Exists(path) ? Assembly.Load(File.ReadAllBytes(path)) : null;
        };
        byte[] output;
        using (var m = ModuleDefinition.ReadModule(Path.Combine(managed, "CatSystem.UnityUtility.dll")))
        {
            Check(CatSystemCompatibility.RepairMultiValue(m), "repair was not applied");
            Check(!CatSystemCompatibility.RepairMultiValue(m), "repair is not idempotent");
            var type = m.GetType("MultiValue");
            Check(type.Fields.First(f=>f.Name=="intValue").Offset==4, "numeric union changed");
            Check(type.Fields.First(f=>f.Name=="stringValue").Offset==8, "reference slot not aligned");
            using(var stream = new MemoryStream()) { m.Write(stream); output=stream.ToArray(); }
        }
        var assembly = Assembly.Load(output);
        var t = assembly.GetType("MultiValue", true);
        var value = Activator.CreateInstance(t);
        const BindingFlags flags = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance;
        Action<string,Type,object> set = (name,type,v) => t.GetMethod(name,flags,null,new[]{type},null).Invoke(value,new[]{v});
        Func<string,object> get = name => t.GetMethod(name,flags,null,Type.EmptyTypes,null).Invoke(value,null);
        set("SetInt",typeof(int),12345); Check((int)get("GetInt")==12345,"int value");
        set("SetString",typeof(string),"reference survives collection");
        GC.Collect(); GC.WaitForPendingFinalizers();
        Check((string)get("GetString")=="reference survives collection","string value");
        set("SetFloat",typeof(float),3.25f); Check((float)get("GetFloat")==3.25f,"float after string");
        var copy = Activator.CreateInstance(t); t.GetMethod("Copy",flags).Invoke(copy,new[]{value});
        Check((float)t.GetMethod("GetFloat",flags).Invoke(copy,null)==3.25f,"numeric copy");
        set("SetIntArray",typeof(int[]),new[]{2,4,6});
        t.GetMethod("Copy",flags).Invoke(copy,new[]{value}); GC.Collect();
        Check(((IEnumerable<int>)t.GetMethod("GetIntArray",flags).Invoke(copy,null)).SequenceEqual(new[]{2,4,6}),"array copy");
        set("SetBool",typeof(bool),true); Check((bool)get("GetBool"),"bool after array");
        using(var m = ModuleDefinition.ReadModule(Path.Combine(managed,"CatSystem.UnityUtility.dll")))
        {
            m.GetType("MultiValue").Fields.First(f=>f.Name=="intValue").Offset=5;
            bool rejected=false; try { CatSystemCompatibility.RepairMultiValue(m); } catch(NotSupportedException) { rejected=true; }
            Check(rejected,"unknown layout accepted");
        }
        Console.WriteLine("PASS: actual MultiValue integer/string/float/bool transitions, GC, copies, idempotence and unknown-layout rejection");
    }
}
