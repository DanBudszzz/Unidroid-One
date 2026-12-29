// A UI image/sprite that fades by a rule image (grayscale wipe, as Ren'Py / many VN engines do).
// Part of the runner's general effect library. Properties:
//   _MaskTex  rule image (r: order, dark first)    _Params  (offset, scale, alpha, unused)
//   with RULE_ON:   alpha *= saturate((rule + offset) * scale)      without:  alpha *= _Params.z
//   SCREEN_RULE: the rule image covers the screen instead of the image's own UVs
// Patches map a game's shader onto it, its property and keyword names included:
//   shader("Game/Shader", "Unidroid/RuleFade", { _GameTex = "_MaskTex", _GameParam = "_Params" }, { GAME_KW = "RULE_ON" })
Shader "Unidroid/RuleFade"
{
    Properties
    {
        [PerRendererData] _MainTex ("Sprite", 2D) = "white" {}
        _MaskTex ("Rule", 2D) = "gray" {}
        _Params ("Rule params (offset, scale, alpha)", Vector) = (0, 1, 1, 0)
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
            #pragma multi_compile __ RULE_ON
            #pragma multi_compile __ SCREEN_RULE
            #include "UnityCG.cginc"
            sampler2D _MainTex, _MaskTex;
            float4 _Params;
            fixed4 _Color;
            struct appdata { float4 vertex : POSITION; float2 uv : TEXCOORD0; fixed4 color : COLOR; };
            struct v2f { float4 pos : SV_POSITION; float2 uv : TEXCOORD0; fixed4 color : COLOR; float4 screen : TEXCOORD1; };
            v2f vert (appdata v)
            {
                v2f o; o.pos = UnityObjectToClipPos(v.vertex); o.uv = v.uv; o.color = v.color * _Color;
                o.screen = ComputeScreenPos(o.pos);
                return o;
            }
            fixed4 frag (v2f i) : SV_Target
            {
                fixed4 c = tex2D(_MainTex, i.uv) * i.color;
            #if RULE_ON
                #if SCREEN_RULE
                float2 ruv = i.screen.xy / max(i.screen.w, 1e-5);
                #else
                float2 ruv = i.uv;
                #endif
                c.a *= saturate((tex2D(_MaskTex, ruv).r + _Params.x) * _Params.y);
            #else
                c.a *= _Params.z;
            #endif
                return c;
            }
            ENDCG
        }
    }
}
