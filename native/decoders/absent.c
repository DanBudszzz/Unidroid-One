// Stand-ins for the decoders of other formats: vgmstream names some hundred of them in its tables and switches, and none of those
// comes up in what FMOD Studio, CRIWARE and Wwise make. A stand-in says "could not be opened". Made by a script from what the linker misses.
const long aac_decoder[64] = {0};
long acm_get_streamfile(void) { return 0; }
const long binka_decoder[64] = {0};
long block_update_adm(void) { return 0; }
long block_update_ast(void) { return 0; }
long block_update_awc(void) { return 0; }
long block_update_caf(void) { return 0; }
long block_update_cf_df(void) { return 0; }
long block_update_cf_df_v5(void) { return 0; }
long block_update_dec(void) { return 0; }
long block_update_ea_1snh(void) { return 0; }
long block_update_ea_schl(void) { return 0; }
long block_update_ea_sns(void) { return 0; }
long block_update_ea_swvr(void) { return 0; }
long block_update_ea_wve_ad10(void) { return 0; }
long block_update_ea_wve_au00(void) { return 0; }
long block_update_filp(void) { return 0; }
long block_update_gsnd(void) { return 0; }
long block_update_halpst(void) { return 0; }
long block_update_hvqm4(void) { return 0; }
long block_update_hwas(void) { return 0; }
long block_update_mul(void) { return 0; }
long block_update_ps2_iab(void) { return 0; }
long block_update_rage_aud(void) { return 0; }
long block_update_rws(void) { return 0; }
long block_update_sthd(void) { return 0; }
long block_update_str_snds(void) { return 0; }
long block_update_thp(void) { return 0; }
long block_update_tt_ad(void) { return 0; }
long block_update_ubi_sce(void) { return 0; }
long block_update_vas(void) { return 0; }
long block_update_vas_kceo(void) { return 0; }
long block_update_vgs(void) { return 0; }
long block_update_vid1(void) { return 0; }
long block_update_vs_mh(void) { return 0; }
long block_update_vs_square(void) { return 0; }
long block_update_vs_str(void) { return 0; }
long block_update_ws_aud(void) { return 0; }
long block_update_wsi(void) { return 0; }
long block_update_xa(void) { return 0; }
long block_update_xa_aiff(void) { return 0; }
long block_update_xvag_subsong(void) { return 0; }
long block_update_xwav(void) { return 0; }
const long cf_df_v40_decoder[64] = {0};
const long cf_df_v41_decoder[64] = {0};
const long cf_df_v5_v40_decoder[64] = {0};
const long compresswave_decoder[64] = {0};
long compresswave_get_streamfile(void) { return 0; }
long decode_acm(void) { return 0; }
long decode_afc(void) { return 0; }
long decode_afc_2bit(void) { return 0; }
long decode_afc_4x(void) { return 0; }
long decode_aica(void) { return 0; }
long decode_alaw(void) { return 0; }
long decode_asf(void) { return 0; }
long decode_aska(void) { return 0; }
long decode_cbd2(void) { return 0; }
long decode_cbd2_int(void) { return 0; }
long decode_circus_adpcm(void) { return 0; }
long decode_circus_vq(void) { return 0; }
long decode_cp_ym(void) { return 0; }
long decode_cwv(void) { return 0; }
long decode_derf(void) { return 0; }
long decode_dpcm_kcej(void) { return 0; }
long decode_dsa(void) { return 0; }
long decode_ea_mt(void) { return 0; }
long decode_ea_xa(void) { return 0; }
long decode_ea_xa_v2(void) { return 0; }
long decode_ea_xas_v0(void) { return 0; }
long decode_ea_xas_v1(void) { return 0; }
long decode_g721(void) { return 0; }
long decode_ice(void) { return 0; }
long decode_l5_555(void) { return 0; }
long decode_lsf(void) { return 0; }
long decode_maxis_xa(void) { return 0; }
long decode_mpc3(void) { return 0; }
long decode_mta2(void) { return 0; }
long decode_mtaf(void) { return 0; }
long decode_nds_procyon(void) { return 0; }
long decode_ngc_dtk(void) { return 0; }
long decode_nwa(void) { return 0; }
long decode_nxap(void) { return 0; }
long decode_oki16(void) { return 0; }
long decode_oki4s(void) { return 0; }
long decode_oki_um(void) { return 0; }
long decode_ongakukan_adp(void) { return 0; }
long decode_pcfx(void) { return 0; }
long decode_sassc(void) { return 0; }
long decode_sdx2(void) { return 0; }
long decode_sdx2_int(void) { return 0; }
long decode_sygnus(void) { return 0; }
long decode_tantalus(void) { return 0; }
long decode_tgc(void) { return 0; }
long decode_ubi_adpcm(void) { return 0; }
long decode_ulaw(void) { return 0; }
long decode_ulaw_int(void) { return 0; }
long decode_vadpcm(void) { return 0; }
long decode_wady(void) { return 0; }
long decode_ws(void) { return 0; }
long decode_xa(void) { return 0; }
long decode_xmd(void) { return 0; }
long flush_ea_mt(void) { return 0; }
long free_acm(void) { return 0; }
long free_circus_vq(void) { return 0; }
long free_ea_mt(void) { return 0; }
long free_ice(void) { return 0; }
long free_nwa(void) { return 0; }
long free_ongakukan_adp(void) { return 0; }
long free_ubi_adpcm(void) { return 0; }
const long imuse_decoder[64] = {0};
const long ka1a_decoder[64] = {0};
const long ka_decoder[64] = {0};
const long mio_decoder[64] = {0};
long nwa_get_streamfile(void) { return 0; }
const long ogg_vorbis_decoder[64] = {0};
long ogg_vorbis_get_streamfile(void) { return 0; }
const long relic_decoder[64] = {0};
long reset_acm(void) { return 0; }
long reset_circus_vq(void) { return 0; }
long reset_ea_mt(void) { return 0; }
long reset_ice(void) { return 0; }
long reset_nwa(void) { return 0; }
long reset_ongakukan_adp(void) { return 0; }
long reset_ubi_adpcm(void) { return 0; }
long seek_acm(void) { return 0; }
long seek_circus_vq(void) { return 0; }
long seek_ea_mt(void) { return 0; }
long seek_ice(void) { return 0; }
long seek_nwa(void) { return 0; }
long seek_ongakukan_adp(void) { return 0; }
long seek_ubi_adpcm(void) { return 0; }
const long tac_decoder[64] = {0};
const long ubimpeg_decoder[64] = {0};
long vorbis_custom_parse_packet_awc(void) { return 0; }
long vorbis_custom_parse_packet_ogl(void) { return 0; }
long vorbis_custom_parse_packet_oor(void) { return 0; }
long vorbis_custom_parse_packet_sk(void) { return 0; }
long vorbis_custom_parse_packet_vid1(void) { return 0; }
long vorbis_custom_setup_init_awc(void) { return 0; }
long vorbis_custom_setup_init_ogl(void) { return 0; }
long vorbis_custom_setup_init_oor(void) { return 0; }
long vorbis_custom_setup_init_sk(void) { return 0; }
long vorbis_custom_setup_init_vid1(void) { return 0; }
