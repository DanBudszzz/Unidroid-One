#if UNIDROID_HYBRIDCLR
using System;

namespace Unidroid
{
    /// <summary>
    /// Games built against .NET Standard reach many BCL types through netstandard.dll, which only forwards them
    /// to System.Drawing, System.Data, System.Numerics... A version runner has none of the game's code at build
    /// time, so nothing would pull those assemblies into the player and the forwards would lead nowhere
    /// ("Could not load type 'System.Drawing.Point' from assembly 'netstandard'"). Referencing one type of each
    /// keeps them in the build; link.xml keeps them whole.
    /// </summary>
    public static class UnidroidFacadeTargets
    {
        public static readonly Type[] Keep =
        {
            typeof(System.Drawing.Point),                                     // System.Drawing
            typeof(System.Data.DataTable),                                    // System.Data
            typeof(System.Numerics.BigInteger),                               // System.Numerics
            typeof(System.Runtime.Serialization.DataContractAttribute),       // System.Runtime.Serialization
            typeof(System.Xml.Linq.XElement),                                 // System.Xml.Linq
            typeof(System.Xml.XmlDocument),                                   // System.Xml
            typeof(System.IO.Compression.ZipArchive),                         // System.IO.Compression
            typeof(System.Net.Http.HttpClient),                               // System.Net.Http
            typeof(System.Transactions.Transaction),                          // System.Transactions
            typeof(System.ComponentModel.Composition.ExportAttribute),        // System.ComponentModel.Composition
            typeof(System.Linq.Enumerable),                                   // System.Core
            typeof(System.Uri),                                               // System
        };
    }
}
#endif
