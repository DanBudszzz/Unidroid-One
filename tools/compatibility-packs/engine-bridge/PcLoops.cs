using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Mono.Cecil;
using Mono.Cecil.Cil;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The engine reads a game's code instruction by instruction, which is some fifty times slower than machine code. Nobody
    /// notices it in a menu, but a loop that goes over every byte of a file (unpacking, decoding, checking) stops the game for
    /// seconds. This picks out the functions that are nothing but arithmetic in a loop, with all they call, and writes them
    /// down for native/src/loops.cpp, which makes machine code of them on the phone. In the game such a function hands over its
    /// numbers and gets the answer; the original stays beside it (NAME$il) for the case that there is no machine code.
    /// </summary>
    public sealed class PcLoops
    {
        // how a value is kept: as in loops.cpp
        const int VOID = 0, I1 = 1, U1 = 2, I2 = 3, U2 = 4, I4 = 5, U4 = 6, I8 = 7, U8 = 8, R4 = 9, R8 = 10, REF = 11, PTR = 12, STRUCT = 13;
        const int Longest = 6000;

        sealed class Refused : Exception { public Refused(string why) : base(why) { } }

        /// <summary>One function, written down.</summary>
        sealed class Item
        {
            public MethodDefinition M; public string No; public List<(int op, long a)> Code; public List<int> More = new List<int>(); public List<int> Types = new List<int>(); public int Args;
            public List<MethodDefinition> Calls = new List<MethodDefinition>(); public List<object> Tokens = new List<object>(); public List<Throw> Throws = new List<Throw>();
            public List<(TypeReference t, int at)> Structs = new List<(TypeReference, int)>(); public List<TypeDefinition> Starts = new List<TypeDefinition>(); public bool Loop;
        }
        /// <summary>throw new Something("..."): machine code can't, so it says which one, and the game's own code makes and throws it.</summary>
        sealed class Throw { public MethodDefinition M; public List<Instruction> Code = new List<Instruction>(); public List<(bool arg, int index, TypeReference type)> Uses = new List<(bool, int, TypeReference)>(); public Dictionary<int, TypeReference> Own = new Dictionary<int, TypeReference>(); }

        readonly Dictionary<MethodDefinition, Item> items = new Dictionary<MethodDefinition, Item>();
        readonly HashSet<string> overridden = new HashSet<string>();
        readonly HashSet<ModuleDefinition> game;
        public readonly Dictionary<string, int> Why = new Dictionary<string, int>();
        public readonly List<string> Names = new List<string>(), Left = new List<string>();
        public int Loops, Taken;

        public PcLoops(IEnumerable<ModuleDefinition> modules)
        {
            game = new HashSet<ModuleDefinition>(modules);
            foreach (var m in game) foreach (var t in m.GetTypes()) foreach (var f in t.Methods) if (f.IsVirtual && !f.IsNewSlot) overridden.Add(f.Name + "/" + f.Parameters.Count);
        }

        /// <summary>Can another DLL make a class based on this one? Then it may also change what its functions do.</summary>
        static bool Seen(TypeDefinition t) { for (; t != null; t = t.DeclaringType) if (!(t.IsPublic || t.IsNestedPublic || t.IsNestedFamily || t.IsNestedFamilyOrAssembly)) return false; return true; }
        bool Closed(MethodDefinition m) => m.IsAssembly || m.IsFamilyAndAssembly || Alone;
        /// <summary>No other DLL of the game is left out here.</summary>
        public bool Alone;

        static string Key(MethodReference f) => f.DeclaringType.FullName + "::" + f.Name + "(" + string.Join(",", f.Parameters.Select(p => p.ParameterType.FullName)) + ")";
        /// <summary>What needs no code of its own; the numbers are the ones in loops.cpp.</summary>
        static readonly Dictionary<string, int> known = new Dictionary<string, int>
        {
            ["System.String::get_Length()"] = 1, ["System.String::get_Chars(System.Int32)"] = 2, ["System.Array::get_Length()"] = 3,
            ["System.Math::Sqrt(System.Double)"] = 4, ["System.Math::Abs(System.Double)"] = 5, ["System.Math::Abs(System.Single)"] = 6, ["System.Math::Floor(System.Double)"] = 8, ["System.Math::Ceiling(System.Double)"] = 9,
            ["System.Math::Sin(System.Double)"] = 10, ["System.Math::Cos(System.Double)"] = 11, ["System.Math::Tan(System.Double)"] = 12, ["System.Math::Atan(System.Double)"] = 13, ["System.Math::Exp(System.Double)"] = 14, ["System.Math::Log(System.Double)"] = 15,
            ["System.Math::Pow(System.Double,System.Double)"] = 16, ["System.Math::Atan2(System.Double,System.Double)"] = 17, ["System.Math::Log10(System.Double)"] = 18, ["System.Math::Asin(System.Double)"] = 19, ["System.Math::Acos(System.Double)"] = 20,
            ["System.Buffer::BlockCopy(System.Array,System.Int32,System.Array,System.Int32,System.Int32)"] = 30, ["System.Array::Copy(System.Array,System.Int32,System.Array,System.Int32,System.Int32)"] = 31,
            ["System.Array::Copy(System.Array,System.Array,System.Int32)"] = 32, ["System.Array::Clear(System.Array,System.Int32,System.Int32)"] = 33,
        };

        static int Kind(TypeReference t)
        {
            while (t is IModifierType q) t = q.ElementType;
            if (t is PinnedType pin) { t = pin.ElementType; if (!(t is ByReferenceType) && !(t is PointerType)) return Kind(t); }
            if (t is ByReferenceType || t is PointerType || t is FunctionPointerType) return PTR;
            if (t is ArrayType) return REF;
            if (t is GenericParameter) throw new Refused("generic");
            switch (t.MetadataType)
            {
                case MetadataType.Void: return VOID; case MetadataType.Boolean: case MetadataType.Byte: return U1; case MetadataType.SByte: return I1;
                case MetadataType.Int16: return I2; case MetadataType.UInt16: case MetadataType.Char: return U2; case MetadataType.Int32: return I4; case MetadataType.UInt32: return U4;
                case MetadataType.Int64: return I8; case MetadataType.UInt64: return U8; case MetadataType.Single: return R4; case MetadataType.Double: return R8;
                case MetadataType.IntPtr: case MetadataType.UIntPtr: return PTR; case MetadataType.String: case MetadataType.Object: case MetadataType.Class: return REF;
                case MetadataType.TypedByReference: throw new Refused("type");
            }
            TypeDefinition d = null; try { d = t.Resolve(); } catch (AssemblyResolutionException) { }
            if (d == null) throw new Refused("unknown type");
            if (d.IsEnum) return Kind(d.Fields.First(f => !f.IsStatic).FieldType);
            if (!d.IsValueType) return REF;
            if (t is GenericInstanceType) throw new Refused("generic");
            return STRUCT;
        }
        /// <summary>Only structs made of numbers: an address inside one would have to be reported to the garbage collector.</summary>
        static void Plain(TypeReference t, int deep = 0)
        {
            var d = t.Resolve(); if (d == null || deep > 4 || d.HasGenericParameters) throw new Refused("struct");
            foreach (var f in d.Fields) if (!f.IsStatic) { int k = Kind(f.FieldType); if (k == REF || k == PTR) throw new Refused("struct with an object"); if (k == STRUCT) Plain(f.FieldType, deep + 1); }
        }
        static bool Statics(TypeDefinition t) => t.Methods.Any(f => f.IsConstructor && f.IsStatic);

        Item Look(MethodDefinition m)
        {
            if (items.TryGetValue(m, out var i)) return i;
            items[m] = i = new Item { M = m };
            if (PcWays.Slow.Contains(m.DeclaringType.FullName + "::" + m.Name)) { i.No = "stopped the game"; return i; }
            try { Write(i); } catch (Refused r) { i.No = r.Message; } catch (AssemblyResolutionException) { i.No = "unknown type"; }
            return i;
        }

        static bool Repeats(MethodDefinition m)
        {
            foreach (var i in m.Body.Instructions)
            {
                if (i.Operand is Instruction to && to.Offset <= i.Offset) return true;
                if (i.Operand is Instruction[] many) foreach (var x in many) if (x.Offset <= i.Offset) return true;
            }
            return false;
        }
        static void Number(MethodDefinition m) { int at = 0; foreach (var i in m.Body.Instructions) { i.Offset = at; at += i.GetSize(); } }

        void Write(Item it)
        {
            var m = it.M;
            if (!m.HasBody) throw new Refused("no code"); if (m.HasGenericParameters || m.DeclaringType.HasGenericParameters) throw new Refused("generic");
            if (m.Body.HasExceptionHandlers) throw new Refused("try"); if (m.IsSynchronized || m.CallingConvention == MethodCallingConvention.VarArg) throw new Refused("kind of function");
            Number(m); var code = m.Body.Instructions; if (code.Count > Longest) throw new Refused("long");
            it.Loop = Repeats(m);
            int Type(TypeReference t) { int k = Kind(t); if (k != STRUCT) return k; Plain(t); return STRUCT | (Token(new Sized(t)) << 8); }
            int Token(object o)
            {
                for (int k = 0; k < it.Tokens.Count; k++) if (Same(it.Tokens[k], o)) return k;
                it.Tokens.Add(o); return it.Tokens.Count - 1;
            }
            int whole = 0, parts = 0;
            void Param(TypeReference t) { int k = Type(t); it.Types.Add(k); if (k == R4 || k == R8) parts++; else whole++; }
            it.Types.Add(Type(m.ReturnType)); if ((it.Types[0] & 255) == STRUCT) throw new Refused("returns a struct");
            if (m.HasThis) { it.Types.Add(m.DeclaringType.IsValueType ? PTR : REF); whole++; }
            foreach (var p in m.Parameters) Param(p.ParameterType);
            if (whole > 8 || parts > 8) throw new Refused("many parameters");
            it.Args = it.Types.Count - 1;
            foreach (var v in m.Body.Variables) it.Types.Add(Type(v.VariableType));
            var at = new Dictionary<Instruction, int>(); for (int k = 0; k < code.Count; k++) at[code[k]] = k;
            var targets = new HashSet<Instruction>(); foreach (var i in code) { if (i.Operand is Instruction t) targets.Add(t); else if (i.Operand is Instruction[] ts) foreach (var x in ts) targets.Add(x); }
            var gone = new Dictionary<int, (int op, long a)>();
            for (int k = 0; k < code.Count; k++) if (code[k].OpCode.Code == Code.Throw) Outline(it, code, k, targets, gone);
            it.Code = new List<(int, long)>(code.Count);
            for (int k = 0; k < code.Count; k++)
            {
                if (gone.TryGetValue(k, out var instead)) { it.Code.Add(instead); continue; }
                var i = code[k]; long a = 0; int op = (ushort)i.OpCode.Value;
                switch (i.OpCode.Code)
                {
                    case Code.Nop: case Code.Dup: case Code.Pop: case Code.Ret: case Code.Ldnull: case Code.Ldlen:
                    case Code.Add: case Code.Sub: case Code.Mul: case Code.Div: case Code.Div_Un: case Code.Rem: case Code.Rem_Un: case Code.And: case Code.Or: case Code.Xor: case Code.Shl: case Code.Shr: case Code.Shr_Un: case Code.Neg: case Code.Not:
                    case Code.Conv_I1: case Code.Conv_I2: case Code.Conv_I4: case Code.Conv_I8: case Code.Conv_R4: case Code.Conv_R8: case Code.Conv_U4: case Code.Conv_U8: case Code.Conv_U2: case Code.Conv_U1: case Code.Conv_I: case Code.Conv_U: case Code.Conv_R_Un:
                    case Code.Ceq: case Code.Cgt: case Code.Cgt_Un: case Code.Clt: case Code.Clt_Un: break;
                    case Code.Ldarg_0: case Code.Ldarg_1: case Code.Ldarg_2: case Code.Ldarg_3: op = 0xFE09; a = i.OpCode.Code - Code.Ldarg_0; break;
                    case Code.Ldloc_0: case Code.Ldloc_1: case Code.Ldloc_2: case Code.Ldloc_3: op = 0xFE0C; a = i.OpCode.Code - Code.Ldloc_0; break;
                    case Code.Stloc_0: case Code.Stloc_1: case Code.Stloc_2: case Code.Stloc_3: op = 0xFE0E; a = i.OpCode.Code - Code.Stloc_0; break;
                    case Code.Ldarg: case Code.Ldarg_S: op = 0xFE09; a = Arg(m, i); break; case Code.Ldarga: case Code.Ldarga_S: op = 0xFE0A; a = Arg(m, i); break; case Code.Starg: case Code.Starg_S: op = 0xFE0B; a = Arg(m, i); break;
                    case Code.Ldloc: case Code.Ldloc_S: op = 0xFE0C; a = ((VariableDefinition)i.Operand).Index; break; case Code.Ldloca: case Code.Ldloca_S: op = 0xFE0D; a = ((VariableDefinition)i.Operand).Index; break;
                    case Code.Stloc: case Code.Stloc_S: op = 0xFE0E; a = ((VariableDefinition)i.Operand).Index; break;
                    case Code.Ldc_I4_M1: case Code.Ldc_I4_0: case Code.Ldc_I4_1: case Code.Ldc_I4_2: case Code.Ldc_I4_3: case Code.Ldc_I4_4: case Code.Ldc_I4_5: case Code.Ldc_I4_6: case Code.Ldc_I4_7: case Code.Ldc_I4_8: op = 0x20; a = i.OpCode.Code - Code.Ldc_I4_0; break;
                    case Code.Ldc_I4_S: op = 0x20; a = (sbyte)i.Operand; break; case Code.Ldc_I4: a = (int)i.Operand; break; case Code.Ldc_I8: a = (long)i.Operand; break;
                    case Code.Ldc_R4: a = BitConverter.ToUInt32(BitConverter.GetBytes((float)i.Operand), 0); break; case Code.Ldc_R8: a = BitConverter.DoubleToInt64Bits((double)i.Operand); break;
                    case Code.Br: case Code.Brfalse: case Code.Brtrue: case Code.Beq: case Code.Bge: case Code.Bgt: case Code.Ble: case Code.Blt: case Code.Bne_Un: case Code.Bge_Un: case Code.Bgt_Un: case Code.Ble_Un: case Code.Blt_Un: a = at[(Instruction)i.Operand]; break;
                    case Code.Br_S: case Code.Brfalse_S: case Code.Brtrue_S: case Code.Beq_S: case Code.Bge_S: case Code.Bgt_S: case Code.Ble_S: case Code.Blt_S: case Code.Bne_Un_S: case Code.Bge_Un_S: case Code.Bgt_Un_S: case Code.Ble_Un_S: case Code.Blt_Un_S: op += 0x38 - 0x2B; a = at[(Instruction)i.Operand]; break;
                    case Code.Switch: a = it.More.Count; var ways = (Instruction[])i.Operand; it.More.Add(ways.Length); foreach (var w in ways) it.More.Add(at[w]); break;
                    case Code.Ldfld: case Code.Ldflda: case Code.Stfld: case Code.Ldsfld: case Code.Ldsflda: case Code.Stsfld: a = Field(it, i, Token); break;
                    case Code.Ldelem_I1: case Code.Ldelem_U1: case Code.Ldelem_I2: case Code.Ldelem_U2: case Code.Ldelem_I4: case Code.Ldelem_U4: case Code.Ldelem_I8: case Code.Ldelem_R4: case Code.Ldelem_R8: case Code.Ldelem_Ref: op = 0xA3; a = Element(i.OpCode.Code); break;
                    case Code.Stelem_I1: case Code.Stelem_I2: case Code.Stelem_I4: case Code.Stelem_I8: case Code.Stelem_R4: case Code.Stelem_R8: op = 0xA4; a = Element(i.OpCode.Code); break;
                    case Code.Ldelem_Any: case Code.Stelem_Any: case Code.Ldelema: a = Type((TypeReference)i.Operand); if (i.OpCode.Code != Code.Ldelem_Any && (a & 255) == REF) throw new Refused("stores objects in a list"); break;
                    case Code.Ldind_I1: case Code.Ldind_U1: case Code.Ldind_I2: case Code.Ldind_U2: case Code.Ldind_I4: case Code.Ldind_U4: case Code.Ldind_I8: case Code.Ldind_R4: case Code.Ldind_R8: case Code.Ldind_Ref: case Code.Ldind_I: op = 0x71; a = Element(i.OpCode.Code); break;
                    case Code.Stind_I1: case Code.Stind_I2: case Code.Stind_I4: case Code.Stind_I8: case Code.Stind_R4: case Code.Stind_R8: op = 0x81; a = Element(i.OpCode.Code); break;
                    case Code.Ldobj: case Code.Stobj: case Code.Initobj: case Code.Sizeof: a = Type((TypeReference)i.Operand); if (i.OpCode.Code != Code.Ldobj && (a & 255) == REF) throw new Refused("stores objects"); break;
                    case Code.Newarr: { var e = (TypeReference)i.Operand; int kind = Type(e); a = Token(new Listed(e)); break; }
                    case Code.Call: case Code.Callvirt: op = 0x28; a = Call(it, (MethodReference)i.Operand, i.OpCode.Code == Code.Callvirt); break;
                    case Code.Newobj: { var c = (MethodReference)i.Operand; if (!c.DeclaringType.IsValueType) throw new Refused("newobj"); int s = Type(c.DeclaringType); if ((s & 255) != STRUCT) throw new Refused("newobj"); long to = Call(it, c, false); if (to < 0) throw new Refused("newobj"); a = to << 32 | (uint)s; break; }
                    default: throw new Refused(i.OpCode.Name);
                }
                it.Code.Add((op, a));
            }
        }
        static int Arg(MethodDefinition m, Instruction i) => ((ParameterDefinition)i.Operand).Index + (m.HasThis ? 1 : 0);   // "this" itself has index -1
        static int Element(Code c)
        {
            switch (c)
            {
                case Code.Ldelem_I1: case Code.Ldind_I1: return I1; case Code.Ldelem_U1: case Code.Ldind_U1: case Code.Stelem_I1: case Code.Stind_I1: return U1; case Code.Ldelem_I2: case Code.Ldind_I2: return I2; case Code.Ldelem_U2: case Code.Ldind_U2: case Code.Stelem_I2: case Code.Stind_I2: return U2;
                case Code.Ldelem_I4: case Code.Ldind_I4: case Code.Stelem_I4: case Code.Stind_I4: return I4; case Code.Ldelem_U4: case Code.Ldind_U4: return U4; case Code.Ldelem_I8: case Code.Ldind_I8: case Code.Stelem_I8: case Code.Stind_I8: return I8;
                case Code.Ldelem_R4: case Code.Ldind_R4: case Code.Stelem_R4: case Code.Stind_R4: return R4; case Code.Ldelem_R8: case Code.Ldind_R8: case Code.Stelem_R8: case Code.Stind_R8: return R8; case Code.Ldind_I: return PTR; default: return REF;
            }
        }

        /// <summary>The size of a struct, the class of a list, a field: only the running engine knows them.</summary>
        sealed class Sized { public readonly TypeReference T; public Sized(TypeReference t) { T = t; } }
        sealed class Listed { public readonly TypeReference T; public Listed(TypeReference t) { T = t; } }
        sealed class Place { public readonly FieldDefinition F; public Place(FieldDefinition f) { F = f; } }
        static bool Same(object a, object b) => a is Sized x && b is Sized y && x.T.FullName == y.T.FullName || a is Listed v && b is Listed w && v.T.FullName == w.T.FullName || a is Place p && b is Place q && p.F == q.F;

        /// <summary>
        /// .NET's and Unity's own functions are read from the DLLs the game came with, but work on objects of the engine here. A
        /// field that has another name in this version (the length of a text was "length", "m_stringLength", now "_stringLength")
        /// can't be used; the function is then left to the interpreter, which calls the engine's own one.
        /// </summary>
        bool Here(FieldDefinition f)
        {
            if (game.Contains(f.Module)) return true;
            if (here.TryGetValue(f, out var yes)) return yes;
            try
            {
                var name = f.DeclaringType.FullName.Replace('/', '+'); const System.Reflection.BindingFlags any = System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.Static | System.Reflection.BindingFlags.DeclaredOnly;
                bool net = name.StartsWith("System.", StringComparison.Ordinal) || name.StartsWith("Microsoft.", StringComparison.Ordinal) || name.StartsWith("Mono.", StringComparison.Ordinal);
                Type t = null; foreach (var a in AppDomain.CurrentDomain.GetAssemblies()) { var n = a.GetName().Name; if (net ? n == "mscorlib" || n.StartsWith("System", StringComparison.Ordinal) || n.StartsWith("Mono.", StringComparison.Ordinal) : n.StartsWith("UnityEngine", StringComparison.Ordinal)) if ((t = a.GetType(name, false)) != null) break; }
                yes = t == null ? !net : t.GetField(f.Name, any) is System.Reflection.FieldInfo g && g.IsStatic == f.IsStatic && g.FieldType.Name == f.FieldType.Name;
            }
            catch (Exception) { yes = false; }
            return here[f] = yes;
        }
        readonly Dictionary<FieldDefinition, bool> here = new Dictionary<FieldDefinition, bool>();

        long Field(Item it, Instruction i, Func<object, int> token)
        {
            var r = (FieldReference)i.Operand; if (r.DeclaringType is GenericInstanceType) throw new Refused("generic"); var f = r.Resolve(); if (f == null) throw new Refused("unknown field");
            if (f.HasCustomAttributes && f.CustomAttributes.Any(c => c.AttributeType.Name == "ThreadStaticAttribute") || f.IsLiteral) throw new Refused("kind of field");
            var c0 = i.OpCode.Code; bool still = c0 == Code.Ldsfld || c0 == Code.Ldsflda || c0 == Code.Stsfld; if (still != f.IsStatic) throw new Refused("kind of field"); if (!Here(f)) throw new Refused("field of another .NET");
            int k = Kind(f.FieldType); if (k == STRUCT) { Plain(f.FieldType); k |= token(new Sized(f.FieldType)) << 8; }
            if (f.IsStatic && Statics(f.DeclaringType) && !it.Starts.Contains(f.DeclaringType)) it.Starts.Add(f.DeclaringType);
            return (long)token(new Place(f)) << 32 | (uint)k;
        }

        long Call(Item it, MethodReference r, bool careful)
        {
            var key = Key(r); if (known.TryGetValue(key, out var n)) return -n;
            if (r is GenericInstanceMethod || r.DeclaringType is GenericInstanceType) throw new Refused("generic call"); if (r.DeclaringType is ArrayType) throw new Refused("table with several sides");
            var m = r.Resolve(); if (m == null) throw new Refused("unknown function");
            if (careful && m.IsVirtual && !m.IsFinal && !m.DeclaringType.IsSealed && (m.IsAbstract || !game.Contains(m.Module) || Seen(m.DeclaringType) && !Closed(m) || overridden.Contains(m.Name + "/" + m.Parameters.Count))) throw new Refused("virtual call");
            if (!m.HasBody) throw new Refused("call to " + key);
            var to = Look(m); if (to.No != null) throw new Refused(game.Contains(m.Module) ? "calls: " + to.No : "call to " + key);
            if (m.IsStatic && Statics(m.DeclaringType) && !it.Starts.Contains(m.DeclaringType)) it.Starts.Add(m.DeclaringType);
            int at = it.Calls.IndexOf(m); if (at < 0) { at = it.Calls.Count; it.Calls.Add(m); }
            return (long)at | (careful ? 1L << 30 : 0);
        }

        static void Outline(Item it, IList<Instruction> code, int at, HashSet<Instruction> targets, Dictionary<int, (int, long)> gone)
        {
            // back to where the stack was empty; nothing may jump in between
            int need = 1, k = at; var t = new Throw { M = it.M };
            while (need > 0)
            {
                if (k == 0 || k != at && targets.Contains(code[k])) throw new Refused("throw");
                var i = code[--k]; if (i.OpCode.FlowControl != FlowControl.Next && i.OpCode.FlowControl != FlowControl.Call) throw new Refused("throw");
                need += Pops(i) - Pushes(i);
            }
            if (targets.Contains(code[at]) && k != at) throw new Refused("throw");
            for (int j = k; j < at; j++)
            {
                var i = code[j]; bool arg = false; int index = -1; TypeReference type = null; var c = i.OpCode.Code;
                if (c >= Code.Ldarg_0 && c <= Code.Ldarg_3) { arg = true; index = c - Code.Ldarg_0; } else if (c == Code.Ldarg || c == Code.Ldarg_S) { arg = true; index = Arg(it.M, i); }
                else if (c >= Code.Ldloc_0 && c <= Code.Ldloc_3) index = c - Code.Ldloc_0; else if (c == Code.Ldloc || c == Code.Ldloc_S) index = ((VariableDefinition)i.Operand).Index;
                else if (c == Code.Ldarga || c == Code.Ldarga_S) { arg = true; index = Arg(it.M, i); } else if (c == Code.Ldloca || c == Code.Ldloca_S) index = ((VariableDefinition)i.Operand).Index;   // only read there: "is " + n
                else if (c >= Code.Stloc_0 && c <= Code.Stloc_3 || c == Code.Stloc || c == Code.Stloc_S) { int n = c <= Code.Stloc_3 ? c - Code.Stloc_0 : ((VariableDefinition)i.Operand).Index; if (!t.Uses.Any(u => !u.arg && u.index == n)) t.Own[n] = it.M.Body.Variables[n].VariableType; else throw new Refused("throw"); }
                else if (c == Code.Starg || c == Code.Starg_S) throw new Refused("throw");
                if (index >= 0 && !arg && t.Own.ContainsKey(index)) index = -1;   // set a moment ago, only for this
                if (index >= 0)
                {
                    if (arg) { if (it.M.HasThis && index == 0) { type = it.M.DeclaringType; if (type.IsValueType) throw new Refused("throw"); } else type = it.M.Parameters[index - (it.M.HasThis ? 1 : 0)].ParameterType; } else type = it.M.Body.Variables[index].VariableType;
                    int kind = Kind(type); if (kind == STRUCT || kind == PTR) throw new Refused("throw"); if (!t.Uses.Any(u => u.arg == arg && u.index == index)) t.Uses.Add((arg, index, type));
                }
                t.Code.Add(i); gone[j] = (0, 0);
            }
            if (t.Uses.Count > 12) throw new Refused("throw");
            gone[at] = (0x7A, (long)it.Throws.Count << 32 | (uint)it.More.Count); it.Throws.Add(t);
            it.More.Add(t.Uses.Count); foreach (var (arg, index, _) in t.Uses) it.More.Add(index << 1 | (arg ? 1 : 0));
        }
        static int Pushes(Instruction i)
        {
            switch (i.OpCode.StackBehaviourPush) { case StackBehaviour.Push0: return 0; case StackBehaviour.Push1_push1: return 2; case StackBehaviour.Varpush: return ((MethodReference)i.Operand).ReturnType.MetadataType == MetadataType.Void ? 0 : 1; default: return 1; }
        }
        static int Pops(Instruction i)
        {
            switch (i.OpCode.StackBehaviourPop)
            {
                case StackBehaviour.Pop0: return 0; case StackBehaviour.Pop1: case StackBehaviour.Popi: case StackBehaviour.Popref: return 1;
                case StackBehaviour.Pop1_pop1: case StackBehaviour.Popi_pop1: case StackBehaviour.Popi_popi: case StackBehaviour.Popi_popi8: case StackBehaviour.Popi_popr4: case StackBehaviour.Popi_popr8: case StackBehaviour.Popref_pop1: case StackBehaviour.Popref_popi: return 2;
                case StackBehaviour.Varpop: var m = (MethodReference)i.Operand; return m.Parameters.Count + (m.HasThis && i.OpCode.Code != Code.Newobj ? 1 : 0);
                default: return 3;
            }
        }

        /// <summary>The functions of a DLL worth making machine code of: they repeat something, and everything they call is known.</summary>
        List<MethodDefinition> Roots(ModuleDefinition m)
        {
            var found = new List<MethodDefinition>();
            foreach (var t in m.GetTypes()) foreach (var f in t.Methods)
                {
                    if (!f.HasBody) continue;
                    if (f.Body.Instructions.Count < 6) continue; Number(f); if (!Repeats(f)) continue;
                    Loops++; var i = Look(f); if (i.No != null) { Why.TryGetValue(i.No, out var n); Why[i.No] = n + 1; Left.Add(f.DeclaringType.FullName + "::" + f.Name + " | " + i.No); continue; }
                    if (f.IsConstructor && f.IsStatic || i.Types.Skip(1).Take(i.Args).Any(k => (k & 255) == STRUCT)) { Why.TryGetValue("start", out var n); Why["start"] = n + 1; continue; }
                    Taken++; found.Add(f); Names.Add(f.DeclaringType.FullName + "::" + f.Name);
                }
            return found;
        }
        public int Count(ModuleDefinition m) => Roots(m).Count;

        // ---- putting it into the game ----
        readonly Dictionary<ModuleDefinition, List<MethodDefinition>> plan = new Dictionary<ModuleDefinition, List<MethodDefinition>>();
        /// <summary>Looks at all of the game's DLLs; to be done before the first of them is changed.</summary>
        public void Plan() { foreach (var m in game) { var r = Roots(m); if (r.Count > 0) plan[m] = r.Count > 60000 ? r.GetRange(0, 60000) : r; } }

        /// <summary>
        /// Changes one DLL; the answer is what loops.cpp reads, null if there is nothing to change. [kind]: a function that takes
        /// (address, address, number, address) and returns a number, which the engine can call as machine code. [owner]: PcLoop.
        /// </summary>
        public byte[] Apply(ModuleDefinition m, TypeReference kind, MethodReference invoke, TypeReference owner, string file)
        {
            if (!plan.TryGetValue(m, out var roots)) return null;
            var ts = m.TypeSystem; const FieldAttributes hidden = FieldAttributes.Assembly | FieldAttributes.Static; const MethodAttributes still = MethodAttributes.Assembly | MethodAttributes.Static | MethodAttributes.HideBySig;
            var holder = new TypeDefinition("Unidroid.Bridged", "Loops", TypeAttributes.NotPublic | TypeAttributes.Abstract | TypeAttributes.Sealed | TypeAttributes.BeforeFieldInit, ts.Object);
            FieldDefinition run = new FieldDefinition("run", hidden, kind), make = new FieldDefinition("make", hidden, kind), unit = new FieldDefinition("unit", hidden, ts.Int64); holder.Fields.Add(run); holder.Fields.Add(make); holder.Fields.Add(unit);
            var row = new PointerType(ts.Int64); var core = ts.CoreLibrary;

            // everything the functions need, each once
            var all = new List<Item>(); var number = new Dictionary<Item, int>(); var tokens = new List<object>(); var throws = new List<Throw>();
            void Add(Item i) { if (number.ContainsKey(i)) return; number[i] = all.Count; all.Add(i); foreach (var c in i.Calls) Add(items[c]); }
            foreach (var r in roots) Add(items[r]);
            var global = new Dictionary<Item, List<int>>(); var first = new Dictionary<Item, int>();
            foreach (var i in all) { global[i] = i.Tokens.Select(t => { int k = tokens.FindIndex(o => Same(o, t)); if (k < 0) { k = tokens.Count; tokens.Add(t); } return k; }).ToList(); first[i] = throws.Count; throws.AddRange(i.Throws); }

            // Open(): is there machine code at all?
            var start = new MethodDefinition("Open", still, ts.Boolean); holder.Methods.Add(start);
            {
                var open = new MethodReference("Open", ts.Object, owner); open.Parameters.Add(new ParameterDefinition(ts.String)); open.Parameters.Add(new ParameterDefinition(ts.Int32));
                var path = new MethodReference("Path", ts.IntPtr, owner); path.Parameters.Add(new ParameterDefinition(ts.String)); var told = new MethodReference("Told", ts.Void, owner); told.Parameters.Add(new ParameterDefinition(ts.String)); told.Parameters.Add(new ParameterDefinition(ts.Int64));
                var il = start.Body.GetILProcessor(); start.Body.InitLocals = true; var at = new VariableDefinition(ts.IntPtr); start.Body.Variables.Add(at); var number0 = new VariableDefinition(ts.Int64); start.Body.Variables.Add(number0); var no = il.Create(OpCodes.Ldc_I4_0);
                void Get(int which) { il.Emit(OpCodes.Ldstr, file); il.Emit(OpCodes.Ldc_I4, which); il.Emit(OpCodes.Call, open); il.Emit(OpCodes.Castclass, kind); }
                il.Emit(OpCodes.Ldstr, file); il.Emit(OpCodes.Call, path); il.Emit(OpCodes.Stloc, at); il.Emit(OpCodes.Ldloc, at); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Beq, no);
                Get(2); il.Emit(OpCodes.Ldloc, at); for (int k = 0; k < 3; k++) { il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); } il.Emit(OpCodes.Callvirt, invoke); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stloc, number0);
                il.Emit(OpCodes.Ldstr, file); il.Emit(OpCodes.Ldloc, number0); il.Emit(OpCodes.Call, told); il.Emit(OpCodes.Ldloc, number0); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Blt, no);
                il.Emit(OpCodes.Ldloc, number0); il.Emit(OpCodes.Stsfld, unit); Get(1); il.Emit(OpCodes.Stsfld, make); Get(0); il.Emit(OpCodes.Stsfld, run); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Ret); il.Append(no); il.Emit(OpCodes.Ret);
            }
            var fail = Fail(m, holder, throws, row, still, core);
            TypeReference Core(string name, bool value) => new TypeReference("System", name, m, core, value);
            var fieldHandle = Core("RuntimeFieldHandle", true); var typeHandle = Core("RuntimeTypeHandle", true);
            var fieldValue = new MethodReference("get_Value", ts.IntPtr, fieldHandle) { HasThis = true }; var typeValue = new MethodReference("get_Value", ts.IntPtr, typeHandle) { HasThis = true };
            var begin = new MethodReference("RunClassConstructor", ts.Void, new TypeReference("System.Runtime.CompilerServices", "RuntimeHelpers", m, core)); begin.Parameters.Add(new ParameterDefinition(typeHandle));
            void Give(ILProcessor il, int which, Action a, Action n, FieldDefinition f) { il.Emit(OpCodes.Ldsfld, f); il.Emit(OpCodes.Ldsfld, unit); il.Emit(OpCodes.Ldc_I4, which); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Add); il.Emit(OpCodes.Conv_I); a(); n(); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I); il.Emit(OpCodes.Callvirt, invoke); }

            for (int r = 0; r < roots.Count; r++)
            {
                var f = roots[r]; var item = items[f];
                // all it needs, and all that needs
                var part = new List<Item>(); void Collect(Item i) { if (part.Contains(i)) return; part.Add(i); foreach (var c in i.Calls) Collect(items[c]); } Collect(item);
                var needs = part.SelectMany(i => global[i]).Distinct().ToList(); var starts = part.SelectMany(i => i.Starts).Distinct().ToList();
                var ready = new MethodDefinition("Ready" + r, still, ts.Void); holder.Methods.Add(ready);
                {
                    var b = ready.Body; b.InitLocals = true; var v = new VariableDefinition(row); b.Variables.Add(v); VariableDefinition fh = null, th = null; var il = b.GetILProcessor();
                    foreach (var t in starts) { il.Emit(OpCodes.Ldtoken, m.ImportReference(t)); il.Emit(OpCodes.Call, begin); }
                    il.Emit(OpCodes.Ldc_I4, Math.Max(16, needs.Count * 16)); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Localloc); il.Emit(OpCodes.Stloc, v);
                    for (int k = 0; k < needs.Count; k++)
                    {
                        void At(int n) { il.Emit(OpCodes.Ldloc, v); if (n > 0) { il.Emit(OpCodes.Ldc_I4, n * 8); il.Emit(OpCodes.Add); } }
                        At(2 * k); il.Emit(OpCodes.Ldc_I4, needs[k]); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stind_I8);
                        if (tokens[needs[k]] is Place p) { if (fh == null) b.Variables.Add(fh = new VariableDefinition(fieldHandle)); il.Emit(OpCodes.Ldtoken, m.ImportReference(p.F)); il.Emit(OpCodes.Stloc, fh); At(2 * k + 1); il.Emit(OpCodes.Ldloca, fh); il.Emit(OpCodes.Call, fieldValue); }
                        else { var t = tokens[needs[k]] is Sized z ? z.T : ((Listed)tokens[needs[k]]).T; if (th == null) b.Variables.Add(th = new VariableDefinition(typeHandle)); il.Emit(OpCodes.Ldtoken, m.ImportReference(t)); il.Emit(OpCodes.Stloc, th); At(2 * k + 1); il.Emit(OpCodes.Ldloca, th); il.Emit(OpCodes.Call, typeValue); }
                        il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stind_I8);
                    }
                    Give(il, r, () => il.Emit(OpCodes.Ldloc, v), () => il.Emit(OpCodes.Ldc_I4, needs.Count), make); il.Emit(OpCodes.Pop); il.Emit(OpCodes.Ret);
                }
                // anything the engine can't give (a class it doesn't have, an error in a class' start): the old way, from then on
                var off = new FieldDefinition("off" + r, hidden, ts.Boolean); holder.Fields.Add(off); var sure = new MethodDefinition("Sure" + r, still, ts.Boolean); holder.Methods.Add(sure);
                {
                    var b = sure.Body; b.InitLocals = true; var ok = new VariableDefinition(ts.Boolean); b.Variables.Add(ok); var il = b.GetILProcessor(); var no = il.Create(OpCodes.Ldc_I4_0); var end = il.Create(OpCodes.Ldloc, ok); var caught = il.Create(OpCodes.Pop);
                    il.Emit(OpCodes.Ldsfld, off); il.Emit(OpCodes.Brtrue, no); var from = il.Create(OpCodes.Call, ready); il.Append(from); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Stloc, ok); il.Emit(OpCodes.Leave, end);
                    il.Append(caught); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Stsfld, off); il.Emit(OpCodes.Leave, end); il.Append(end); il.Emit(OpCodes.Ret); il.Append(no); il.Emit(OpCodes.Ret);
                    b.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch) { TryStart = from, TryEnd = caught, HandlerStart = caught, HandlerEnd = end, CatchType = Core("Exception", false) });
                }
                Enter(m, f, item, r, kind, sure, start, fail, run, row, ts, (il, state) => Give(il, r, () => il.Emit(OpCodes.Ldloc, state), () => il.Emit(OpCodes.Ldc_I4_0), run));
            }
            m.Types.Add(holder);
            return Written(roots, all, number, global, first, tokens);
        }

        /// <summary>The function as the game now calls it: hands over its numbers, or goes the old way.</summary>
        static void Enter(ModuleDefinition m, MethodDefinition f, Item item, int r, TypeReference kind, MethodDefinition ready, MethodDefinition start, MethodDefinition fail, FieldDefinition run, TypeReference row, TypeSystem ts, Action<ILProcessor, VariableDefinition> give)
        {
            var old = new MethodDefinition(f.Name + "$il", MethodAttributes.Assembly | MethodAttributes.HideBySig | (f.IsStatic ? MethodAttributes.Static : 0), f.ReturnType) { HasThis = f.HasThis };
            foreach (var p in f.Parameters) old.Parameters.Add(new ParameterDefinition(p.Name, ParameterAttributes.None, p.ParameterType));
            var from = f.Body; var to = old.Body; to.InitLocals = from.InitLocals; to.MaxStackSize = from.MaxStackSize;
            var locals = from.Variables.ToList(); from.Variables.Clear(); foreach (var v in locals) to.Variables.Add(v);
            var code = from.Instructions.ToList(); from.Instructions.Clear(); foreach (var i in code) { if (i.Operand is ParameterDefinition p) i.Operand = p.Index < 0 ? to.ThisParameter : old.Parameters[p.Index]; to.Instructions.Add(i); }
            f.DeclaringType.Methods.Add(old); f.DebugInformation.SequencePoints.Clear(); f.DebugInformation.Scope = null;

            var b = f.Body = new MethodBody(f) { InitLocals = true }; var il = b.GetILProcessor(); var state = new VariableDefinition(row); b.Variables.Add(state); int back = item.Types[0]; var answer = new VariableDefinition(ts.Int64); b.Variables.Add(answer);
            var slow = il.Create(OpCodes.Nop); var on = il.Create(OpCodes.Ldc_I4, 160); var again = il.Create(OpCodes.Nop); var bad = il.Create(OpCodes.Nop); var fails = il.Create(OpCodes.Nop); var all = new List<ParameterDefinition>(); if (f.HasThis) all.Add(b.ThisParameter); all.AddRange(f.Parameters);
            il.Emit(OpCodes.Ldsfld, run); il.Emit(OpCodes.Brtrue, on); il.Emit(OpCodes.Call, start); il.Emit(OpCodes.Brfalse, slow);
            il.Append(on); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Localloc); il.Emit(OpCodes.Stloc, state);
            il.Append(again);
            for (int k = 0; k < all.Count; k++)
            {
                il.Emit(OpCodes.Ldloc, state); il.Emit(OpCodes.Ldc_I4, 16 + 8 * k); il.Emit(OpCodes.Add); il.Emit(OpCodes.Ldarg, all[k]);
                switch (item.Types[k + 1] & 255) { case REF: il.Emit(OpCodes.Stind_Ref); break; case PTR: il.Emit(OpCodes.Stind_I); break; case R4: il.Emit(OpCodes.Stind_R4); break; case R8: il.Emit(OpCodes.Stind_R8); break; case U4: case U1: case U2: il.Emit(OpCodes.Conv_U8); il.Emit(OpCodes.Stind_I8); break; default: il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stind_I8); break; }
            }
            give(il, state); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Stloc, answer);
            il.Emit(OpCodes.Ldloc, state); il.Emit(OpCodes.Ldind_I8); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Bne_Un, bad);
            Result(il, back, answer); il.Emit(OpCodes.Ret);
            il.Append(bad); il.Emit(OpCodes.Ldloc, state); il.Emit(OpCodes.Ldind_I8); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Bne_Un, fails); il.Emit(OpCodes.Call, ready); il.Emit(OpCodes.Brtrue, again); il.Emit(OpCodes.Br, slow);
            il.Append(fails); il.Emit(OpCodes.Ldloc, state); il.Emit(OpCodes.Ldind_I8); il.Emit(OpCodes.Ldc_I4_2); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Beq, slow); il.Emit(OpCodes.Ldloc, state); il.Emit(OpCodes.Call, fail); Result(il, back, answer); il.Emit(OpCodes.Ret);
            il.Append(slow); foreach (var p in all) il.Emit(OpCodes.Ldarg, p); il.Emit(OpCodes.Call, old); il.Emit(OpCodes.Ret);
        }
        static void Result(ILProcessor il, int kind, VariableDefinition answer)
        {
            switch (kind & 255)
            {
                case VOID: return; case REF: il.Emit(OpCodes.Ldloca, answer); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Ldind_Ref); return; case R4: il.Emit(OpCodes.Ldloca, answer); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Ldind_R4); return; case R8: il.Emit(OpCodes.Ldloca, answer); il.Emit(OpCodes.Conv_U); il.Emit(OpCodes.Ldind_R8); return;
                case PTR: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_I); return; case I8: case U8: il.Emit(OpCodes.Ldloc, answer); return;
                case I1: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_I1); return; case U1: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_U1); return; case I2: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_I2); return; case U2: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_U2); return;
                default: il.Emit(OpCodes.Ldloc, answer); il.Emit(OpCodes.Conv_I4); return;
            }
        }

        /// <summary>Throws what the machine code met.</summary>
        static MethodDefinition Fail(ModuleDefinition m, TypeDefinition holder, List<Throw> throws, TypeReference row, MethodAttributes still, IMetadataScope core)
        {
            var ts = m.TypeSystem; var f = new MethodDefinition("Fail", still, ts.Void); f.Parameters.Add(new ParameterDefinition("state", ParameterAttributes.None, row)); holder.Methods.Add(f); var il = f.Body.GetILProcessor(); f.Body.InitLocals = true;
            var ways = new List<Instruction>(); var tail = new List<Action>(); string[] names = { null, null, null, "NullReferenceException", "IndexOutOfRangeException", "DivideByZeroException", "OverflowException", "ArgumentException" };
            for (int k = 0; k < 16 + throws.Count; k++) ways.Add(il.Create(OpCodes.Nop));
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldind_I8); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Switch, ways.ToArray()); il.Emit(OpCodes.Ret);
            for (int k = 0; k < 16; k++)
            {
                il.Append(ways[k]);
                if (k < names.Length && names[k] != null) { il.Emit(OpCodes.Newobj, new MethodReference(".ctor", ts.Void, new TypeReference("System", names[k], m, core)) { HasThis = true }); il.Emit(OpCodes.Throw); }
                else if (k == 8) { il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, 16); il.Emit(OpCodes.Add); il.Emit(OpCodes.Ldind_Ref); il.Emit(OpCodes.Castclass, new TypeReference("System", "Exception", m, core)); il.Emit(OpCodes.Throw); }
                else il.Emit(OpCodes.Ret);
            }
            for (int k = 0; k < throws.Count; k++)
            {
                var t = throws[k]; var g = new MethodDefinition("Throw" + k, still, ts.Void); holder.Methods.Add(g); foreach (var (_, i, type) in t.Uses) g.Parameters.Add(new ParameterDefinition("v" + i, ParameterAttributes.None, m.ImportReference(type)));
                var gl = g.Body.GetILProcessor(); g.Body.InitLocals = true; var own = new Dictionary<int, VariableDefinition>(); foreach (var o in t.Own) { var v = new VariableDefinition(m.ImportReference(o.Value)); g.Body.Variables.Add(v); own[o.Key] = v; }
                foreach (var i in t.Code)
                {
                    var c = i.OpCode.Code; bool arg = false; int index = -1;
                    if (c >= Code.Ldarg_0 && c <= Code.Ldarg_3) { arg = true; index = c - Code.Ldarg_0; } else if (c == Code.Ldarg || c == Code.Ldarg_S) { arg = true; index = Arg(t.M, i); } else if (c >= Code.Ldloc_0 && c <= Code.Ldloc_3) index = c - Code.Ldloc_0; else if (c == Code.Ldloc || c == Code.Ldloc_S) index = ((VariableDefinition)i.Operand).Index;
                    bool where = c == Code.Ldarga || c == Code.Ldarga_S || c == Code.Ldloca || c == Code.Ldloca_S; if (where) { arg = c == Code.Ldarga || c == Code.Ldarga_S; index = arg ? Arg(t.M, i) : ((VariableDefinition)i.Operand).Index; }
                    int put = c >= Code.Stloc_0 && c <= Code.Stloc_3 ? c - Code.Stloc_0 : c == Code.Stloc || c == Code.Stloc_S ? ((VariableDefinition)i.Operand).Index : -1; if (put >= 0) { gl.Emit(OpCodes.Stloc, own[put]); continue; }
                    if (index >= 0 && !arg && own.TryGetValue(index, out var kept)) { gl.Emit(where ? OpCodes.Ldloca : OpCodes.Ldloc, kept); continue; }
                    if (index >= 0) { gl.Emit(where ? OpCodes.Ldarga : OpCodes.Ldarg, g.Parameters[t.Uses.FindIndex(u => u.arg == arg && u.index == index)]); continue; }
                    Instruction x = Instruction.Create(OpCodes.Nop); x.OpCode = i.OpCode; x.Operand = i.Operand is MethodReference mr ? m.ImportReference(mr) : i.Operand is FieldReference fr ? m.ImportReference(fr) : i.Operand is TypeReference tr ? m.ImportReference(tr) : i.Operand; gl.Append(x);
                }
                gl.Emit(OpCodes.Throw);
                il.Append(ways[16 + k]);
                for (int n = 0; n < t.Uses.Count; n++)
                {
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, 16 + 8 * n); il.Emit(OpCodes.Add);
                    switch (Kind(t.Uses[n].type)) { case REF: il.Emit(OpCodes.Ldind_Ref); break; case R4: il.Emit(OpCodes.Ldind_R4); break; case R8: il.Emit(OpCodes.Ldind_R8); break; case I8: case U8: il.Emit(OpCodes.Ldind_I8); break; case I1: il.Emit(OpCodes.Ldind_I1); break; case U1: il.Emit(OpCodes.Ldind_U1); break; case I2: il.Emit(OpCodes.Ldind_I2); break; case U2: il.Emit(OpCodes.Ldind_U2); break; default: il.Emit(OpCodes.Ldind_I4); break; }
                }
                il.Emit(OpCodes.Call, g); il.Emit(OpCodes.Ret);
            }
            return f;
        }

        static byte[] Written(List<MethodDefinition> roots, List<Item> all, Dictionary<Item, int> number, Dictionary<Item, List<int>> global, Dictionary<Item, int> first, List<object> tokens)
        {
            var o = new MemoryStream(); var w = new BinaryWriter(o); void List(IEnumerable<int> l) { var a = l.ToList(); w.Write(a.Count); foreach (var x in a) w.Write(x); }
            w.Write(0x31504C55); w.Write(tokens.Count); foreach (var t in tokens) w.Write((byte)(t is Sized ? 0 : t is Listed ? 1 : ((Place)t).F.IsStatic ? 3 : 2));
            var at = all.ToDictionary(i => i.M); w.Write(all.Count);
            foreach (var i in all)
            {
                var name = Encoding.UTF8.GetBytes(i.M.DeclaringType.FullName + "::" + i.M.Name); w.Write(name.Length); w.Write(name); w.Write(i.Args); List(i.Types); List(i.More); List(global[i]); List(i.Calls.Select(c => number[at[c]])); List(i.Throws.Select((_, k) => first[i] + k));
                w.Write(i.Code.Count); foreach (var (op, a) in i.Code) { w.Write((ushort)op); w.Write(a); }
            }
            List(roots.Select(r => number[at[r]])); w.Flush(); return o.ToArray();
        }
    }
}
