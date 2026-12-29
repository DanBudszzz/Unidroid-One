using System;
using System.Runtime.InteropServices;

namespace Unidroid.Compat.EngineBridge
{
    /// <summary>
    /// The functions of System.Runtime.InteropServices.Marshal that follow a pointer. An add-on made for the PC answers
    /// with "nothing" here (see PcLibraries); .NET reports a null pointer as an error the game can go on from, this engine
    /// would read at address 0 and take the whole app with it.
    /// </summary>
    public static class PcMemory
    {
        static IntPtr At(IntPtr p) => p.ToInt64() < 0 || p.ToInt64() > 4095 ? p : throw new ArgumentNullException("ptr", "The library that should have given this address doesn't exist on Android.");

        public static void Copy(IntPtr source, byte[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(byte[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, char[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(char[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, short[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(short[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, int[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(int[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, long[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(long[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, float[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(float[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, double[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(double[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);
        public static void Copy(IntPtr source, IntPtr[] destination, int startIndex, int length) => Marshal.Copy(At(source), destination, startIndex, length);
        public static void Copy(IntPtr[] source, int startIndex, IntPtr destination, int length) => Marshal.Copy(source, startIndex, At(destination), length);

        public static byte ReadByte(IntPtr ptr) => Marshal.ReadByte(At(ptr));
        public static byte ReadByte(IntPtr ptr, int ofs) => Marshal.ReadByte(At(ptr), ofs);
        public static void WriteByte(IntPtr ptr, byte val) => Marshal.WriteByte(At(ptr), val);
        public static void WriteByte(IntPtr ptr, int ofs, byte val) => Marshal.WriteByte(At(ptr), ofs, val);
        public static short ReadInt16(IntPtr ptr) => Marshal.ReadInt16(At(ptr));
        public static short ReadInt16(IntPtr ptr, int ofs) => Marshal.ReadInt16(At(ptr), ofs);
        public static void WriteInt16(IntPtr ptr, short val) => Marshal.WriteInt16(At(ptr), val);
        public static void WriteInt16(IntPtr ptr, int ofs, short val) => Marshal.WriteInt16(At(ptr), ofs, val);
        public static int ReadInt32(IntPtr ptr) => Marshal.ReadInt32(At(ptr));
        public static int ReadInt32(IntPtr ptr, int ofs) => Marshal.ReadInt32(At(ptr), ofs);
        public static void WriteInt32(IntPtr ptr, int val) => Marshal.WriteInt32(At(ptr), val);
        public static void WriteInt32(IntPtr ptr, int ofs, int val) => Marshal.WriteInt32(At(ptr), ofs, val);
        public static long ReadInt64(IntPtr ptr) => Marshal.ReadInt64(At(ptr));
        public static long ReadInt64(IntPtr ptr, int ofs) => Marshal.ReadInt64(At(ptr), ofs);
        public static void WriteInt64(IntPtr ptr, long val) => Marshal.WriteInt64(At(ptr), val);
        public static void WriteInt64(IntPtr ptr, int ofs, long val) => Marshal.WriteInt64(At(ptr), ofs, val);
        public static IntPtr ReadIntPtr(IntPtr ptr) => Marshal.ReadIntPtr(At(ptr));
        public static IntPtr ReadIntPtr(IntPtr ptr, int ofs) => Marshal.ReadIntPtr(At(ptr), ofs);
        public static void WriteIntPtr(IntPtr ptr, IntPtr val) => Marshal.WriteIntPtr(At(ptr), val);
        public static void WriteIntPtr(IntPtr ptr, int ofs, IntPtr val) => Marshal.WriteIntPtr(At(ptr), ofs, val);

        /// <summary>(.NET answers this one with null.)</summary>
        public static object PtrToStructure(IntPtr ptr, Type structureType) => ptr == IntPtr.Zero ? null : Marshal.PtrToStructure(ptr, structureType);
        public static void PtrToStructure(IntPtr ptr, object structure) => Marshal.PtrToStructure(At(ptr), structure);
        public static T PtrToStructure<T>(IntPtr ptr) => Marshal.PtrToStructure<T>(At(ptr));
        public static Delegate GetDelegateForFunctionPointer(IntPtr ptr, Type t) => Marshal.GetDelegateForFunctionPointer(At(ptr), t);
        public static TDelegate GetDelegateForFunctionPointer<TDelegate>(IntPtr ptr) => Marshal.GetDelegateForFunctionPointer<TDelegate>(At(ptr));
    }
}
