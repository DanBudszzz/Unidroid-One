using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using Mono.Cecil;
using Unidroid;
class BuildGraph {
 static void Main(string[] args) {
  var names=File.ReadAllLines(args[2]);
  if (!File.Exists(Path.Combine(args[1], "mscorlib.dll"))) throw new Exception("Stripped AOT files are unavailable; use a completed build or an immutable snapshot");
  var refs=new Dictionary<string,string[]>();
  foreach(var file in Directory.GetFiles(args[1],"*.dll"))using(var m=ModuleDefinition.ReadModule(file))refs[m.Assembly.Name.Name]=m.AssemblyReferences.Select(r=>r.Name).ToArray();
  foreach(var name in names) {
   var bytes=AssemblyPatcher.Patch(File.ReadAllBytes(Path.Combine(args[0],name+".dll")),new string[0],new AssemblyPatcher.Report(),args[0],!name.StartsWith("Unity.")&&!name.StartsWith("UnityEngine")&&!name.StartsWith("Mono.")&&!name.StartsWith("System"));
   using(var m=ModuleDefinition.ReadModule(new MemoryStream(bytes))) refs[name]=m.AssemblyReferences.Select(r=>r.Name=="BuildGraph"?"Unidroid.Runtime":r.Name).ToArray();
  }
  var missing=refs.SelectMany(m=>m.Value.Where(r=>r!="netstandard"&&!refs.ContainsKey(r)).Select(r=>m.Key+" -> "+r)).Distinct().ToList();
  if(missing.Count!=0)throw new Exception(string.Join("\n",missing));
  Console.WriteLine("PASS: all "+names.Length+" freshly patched sample DLLs and "+(refs.Count-names.Length)+" stripped AOT DLLs have a complete HybridCLR dependency graph");
 }
}
