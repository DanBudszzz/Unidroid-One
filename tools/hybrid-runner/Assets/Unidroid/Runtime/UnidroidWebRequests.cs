using System;
using UnityEngine.Networking;

namespace Unidroid
{
    public static class UnidroidWebRequests
    {
        public static UnityWebRequest Get(string uri) => UnityWebRequest.Get(UnidroidFiles.ReadUrl(uri));
        public static UnityWebRequest Get(Uri uri) => Get(uri.AbsoluteUri);
    }
}
