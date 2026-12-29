// Wipes from _FromTex to _ToTex in the order of a mask (_MaskTex.r, white first) by _Progress, soft edge _Ramp.
// Part of the runner's general effect library: patches map a game's PC-only shader onto it with
// shader("Game/Shader", "Unidroid/MaskWipe", { gameProperty = "_Progress", ... }).
Shader "Unidroid/MaskWipe"
{
    Properties
    {
        [PerRendererData] _MainTex ("Sprite", 2D) = "white" {}
        _FromTex ("From", 2D) = "black" {}
        _ToTex ("To", 2D) = "black" {}
        _MaskTex ("Mask", 2D) = "white" {}
        _Progress ("Progress", Float) = 0
        _Ramp ("Ramp", Float) = 0.0625
        _Color ("Tint", Color) = (1,1,1,1)
        _StencilComp ("Stencil Comparison", Float) = 8
        _Stencil ("Stencil ID", Float) = 0
        _StencilOp ("Stencil Operation", Float) = 0
        _StencilWriteMask ("Stencil Write Mask", Float) = 255
        _StencilReadMask ("Stencil Read Mask", Float) = 255
        _ColorMask ("Color Mask", Float) = 15
    }
    SubShader
    {
        Tags { "Queue"="Transparent" "IgnoreProjector"="True" "RenderType"="Transparent" "PreviewType"="Plane" "CanUseSpriteAtlas"="True" }
        Stencil { Ref [_Stencil] Comp [_StencilComp] Pass [_StencilOp] ReadMask [_StencilReadMask] WriteMask [_StencilWriteMask] }
        Cull Off Lighting Off ZWrite Off ZTest [unity_GUIZTestMode]
        Blend SrcAlpha OneMinusSrcAlpha
        ColorMask [_ColorMask]
        Pass
        {
            CGPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "UnityCG.cginc"
            sampler2D _MainTex, _FromTex, _ToTex, _MaskTex;
            fixed4 _Color;
            float _Progress, _Ramp;
            struct appdata { float4 vertex : POSITION; float2 uv : TEXCOORD0; fixed4 color : COLOR; };
            struct v2f { float4 pos : SV_POSITION; float2 uv : TEXCOORD0; fixed4 color : COLOR; };
            v2f vert (appdata v) { v2f o; o.pos = UnityObjectToClipPos(v.vertex); o.uv = v.uv; o.color = v.color * _Color; return o; }
            fixed4 frag (v2f i) : SV_Target
            {
                float r = _Ramp > 1.0 ? _Ramp / 256.0 : max(_Ramp, 0.001);   // Ren'Py ramps are 0..256
                float t = saturate((tex2D(_MaskTex, i.uv).r + saturate(_Progress) * (1.0 + r) - 1.0) / r);
                return lerp(tex2D(_FromTex, i.uv), tex2D(_ToTex, i.uv), t) * i.color;
            }
            ENDCG
        }
    }
}
