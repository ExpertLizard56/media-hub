// The bridge between Mpeg2Decoder (Kotlin) and libmpeg2: decodes MPEG-2 pictures into the YUV
// buffers Media3 hands out, and draws a decoded picture onto the screen's Surface. Driven the way
// Android's own wrapper drives it (frameworks/av C2SoftMpeg2Dec.cpp): de-interlacing on, YUV
// 4:2:0 planar out, a picture's output buffers supplied with each decode call.

#include <android/native_window_jni.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "iv_datatypedef.h"
#include "iv.h"
#include "ivd.h"
#include "impeg2d.h"

namespace {

// Returned by decode, besides the output picture's timestamp slot (0 or more).
constexpr jint kNoPicture = -1;
// The stream's pictures are bigger than the decoder was made for: make it again, decode again.
constexpr jint kNeedsReinit = -2;
constexpr jint kFatal = -3;

// What ANativeWindow_setBuffersGeometry calls YV12: Y, then V, then U.
constexpr int32_t kFormatYv12 = 0x32315659;
constexpr uint32_t kMaxCores = 4;

uint32_t Align128(uint32_t x) { return (x + 127) & ~127u; }

void* AlignedMalloc(WORD32 alignment, WORD32 size) {
  void* p = nullptr;
  return posix_memalign(&p, alignment, size) == 0 ? p : nullptr;
}

struct Context {
  iv_obj_t* handle = nullptr;
  iv_mem_rec_t* mem_records = nullptr;
  uint32_t num_mem_records = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  uint32_t stride = 0;
  // What the pictures turned out to be when they didn't fit (kNeedsReinit).
  uint32_t wanted_width = 0;
  uint32_t wanted_height = 0;

  ANativeWindow* window = nullptr;
  jobject surface = nullptr;  // global reference
  int32_t window_width = 0;
  int32_t window_height = 0;
};

IV_API_CALL_STATUS_T Call(Context* c, void* ip, void* op) {
  return impeg2d_api_function(c->handle, ip, op);
}

void DeleteDecoder(Context* c) {
  if (c->handle != nullptr) {
    // Also joins the decoder's threads.
    iv_retrieve_mem_rec_ip_t ip = {};
    iv_retrieve_mem_rec_op_t op = {};
    ip.u4_size = sizeof(ip);
    ip.e_cmd = IV_CMD_RETRIEVE_MEMREC;
    ip.pv_mem_rec_location = c->mem_records;
    op.u4_size = sizeof(op);
    Call(c, &ip, &op);
  }
  if (c->mem_records != nullptr) {
    for (uint32_t i = 0; i < c->num_mem_records; i++) free(c->mem_records[i].pv_base);
    free(c->mem_records);
  }
  c->mem_records = nullptr;
  c->num_mem_records = 0;
  c->handle = nullptr;
}

bool SetDisplayStride(Context* c) {
  ivd_ctl_set_config_ip_t ip = {};
  ivd_ctl_set_config_op_t op = {};
  ip.u4_size = sizeof(ip);
  ip.e_cmd = IVD_CMD_VIDEO_CTL;
  ip.e_sub_cmd = IVD_CMD_CTL_SETPARAMS;
  ip.u4_disp_wd = c->stride;
  ip.e_frm_skip_mode = IVD_SKIP_NONE;
  ip.e_frm_out_mode = IVD_DISPLAY_FRAME_OUT;
  ip.e_vid_dec_mode = IVD_DECODE_FRAME;
  op.u4_size = sizeof(op);
  return Call(c, &ip, &op) == IV_SUCCESS;
}

void SetCores(Context* c) {
  impeg2d_ctl_set_num_cores_ip_t ip = {};
  impeg2d_ctl_set_num_cores_op_t op = {};
  ip.u4_size = sizeof(ip);
  ip.e_cmd = IVD_CMD_VIDEO_CTL;
  ip.e_sub_cmd = (IVD_CONTROL_API_COMMAND_TYPE_T)IMPEG2D_CMD_CTL_SET_NUM_CORES;
  long cpus = sysconf(_SC_NPROCESSORS_ONLN);
  ip.u4_num_cores = cpus > 0 && (uint32_t)cpus < kMaxCores ? (uint32_t)cpus : kMaxCores;
  op.u4_size = sizeof(op);
  Call(c, &ip, &op);
}

bool CreateDecoder(Context* c, uint32_t width, uint32_t height) {
  c->width = width;
  c->height = height;
  c->stride = Align128(width);

  iv_num_mem_rec_ip_t num_ip = {};
  iv_num_mem_rec_op_t num_op = {};
  num_ip.u4_size = sizeof(num_ip);
  num_ip.e_cmd = IV_CMD_GET_NUM_MEM_REC;
  num_op.u4_size = sizeof(num_op);
  if (impeg2d_api_function(nullptr, &num_ip, &num_op) != IV_SUCCESS) return false;
  c->num_mem_records = num_op.u4_num_mem_rec;

  c->mem_records = (iv_mem_rec_t*)AlignedMalloc(128, c->num_mem_records * sizeof(iv_mem_rec_t));
  if (c->mem_records == nullptr) return false;
  memset(c->mem_records, 0, c->num_mem_records * sizeof(iv_mem_rec_t));
  for (uint32_t i = 0; i < c->num_mem_records; i++) c->mem_records[i].u4_size = sizeof(iv_mem_rec_t);

  impeg2d_fill_mem_rec_ip_t fill_ip = {};
  impeg2d_fill_mem_rec_op_t fill_op = {};
  fill_ip.s_ivd_fill_mem_rec_ip_t.u4_size = sizeof(fill_ip);
  fill_ip.s_ivd_fill_mem_rec_ip_t.e_cmd = IV_CMD_FILL_NUM_MEM_REC;
  fill_ip.s_ivd_fill_mem_rec_ip_t.pv_mem_rec_location = c->mem_records;
  fill_ip.s_ivd_fill_mem_rec_ip_t.u4_max_frm_wd = width;
  fill_ip.s_ivd_fill_mem_rec_ip_t.u4_max_frm_ht = height;
  fill_ip.u4_share_disp_buf = 0;
  fill_ip.e_output_format = IV_YUV_420P;
  fill_ip.u4_deinterlace = 1;
  fill_ip.u4_keep_threads_active = 0;
  fill_op.s_ivd_fill_mem_rec_op_t.u4_size = sizeof(fill_op);
  if (impeg2d_api_function(nullptr, &fill_ip, &fill_op) != IV_SUCCESS) return false;
  for (uint32_t i = 0; i < c->num_mem_records; i++) {
    iv_mem_rec_t* r = &c->mem_records[i];
    r->pv_base = AlignedMalloc(r->u4_mem_alignment, r->u4_mem_size);
    if (r->pv_base == nullptr) return false;
  }

  impeg2d_init_ip_t init_ip = {};
  impeg2d_init_op_t init_op = {};
  init_ip.s_ivd_init_ip_t.u4_size = sizeof(init_ip);
  init_ip.s_ivd_init_ip_t.e_cmd = (IVD_API_COMMAND_TYPE_T)IV_CMD_INIT;
  init_ip.s_ivd_init_ip_t.pv_mem_rec_location = c->mem_records;
  init_ip.s_ivd_init_ip_t.u4_frm_max_wd = width;
  init_ip.s_ivd_init_ip_t.u4_frm_max_ht = height;
  init_ip.s_ivd_init_ip_t.u4_num_mem_rec = c->num_mem_records;
  init_ip.s_ivd_init_ip_t.e_output_format = IV_YUV_420P;
  init_ip.u4_share_disp_buf = 0;
  init_ip.u4_deinterlace = 1;
  init_ip.u4_keep_threads_active = 0;
  init_op.s_ivd_init_op_t.u4_size = sizeof(init_op);
  c->handle = (iv_obj_t*)c->mem_records[0].pv_base;
  c->handle->pv_fxns = (void*)impeg2d_api_function;
  c->handle->u4_size = sizeof(iv_obj_t);
  if (Call(c, &init_ip, &init_op) != IV_SUCCESS) return false;

  SetCores(c);
  return SetDisplayStride(c);
}

void ResetDecoder(Context* c) {
  ivd_ctl_reset_ip_t ip = {};
  ivd_ctl_reset_op_t op = {};
  ip.u4_size = sizeof(ip);
  ip.e_cmd = IVD_CMD_VIDEO_CTL;
  ip.e_sub_cmd = IVD_CMD_CTL_RESET;
  op.u4_size = sizeof(op);
  Call(c, &ip, &op);
  SetCores(c);
  SetDisplayStride(c);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeInit(
    JNIEnv*, jclass, jint width, jint height) {
  if (width <= 0 || height <= 0) return 0;
  Context* c = new Context();
  if (!CreateDecoder(c, (uint32_t)width, (uint32_t)height)) {
    DeleteDecoder(c);
    delete c;
    return 0;
  }
  return reinterpret_cast<jlong>(c);
}

// The pictures changed size: the decoder is made again in the same context, so the Surface it
// draws on (used from the playback thread) is never freed under it. False if that failed.
JNIEXPORT jboolean JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeReinit(
    JNIEnv*, jclass, jlong ctx, jint width, jint height) {
  Context* c = reinterpret_cast<Context*>(ctx);
  DeleteDecoder(c);
  if (width <= 0 || height <= 0 || !CreateDecoder(c, (uint32_t)width, (uint32_t)height)) {
    DeleteDecoder(c);
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

JNIEXPORT jint JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeStride(JNIEnv*, jclass, jlong ctx) {
  return (jint) reinterpret_cast<Context*>(ctx)->stride;
}

JNIEXPORT jint JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeWantedWidth(JNIEnv*, jclass, jlong ctx) {
  return (jint) reinterpret_cast<Context*>(ctx)->wanted_width;
}

JNIEXPORT jint JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeWantedHeight(JNIEnv*, jclass, jlong ctx) {
  return (jint) reinterpret_cast<Context*>(ctx)->wanted_height;
}

// Decodes one access unit. A picture ready for display is written into [out] (stride x height
// Y, then U, then V at half stride) and its timestamp slot returned; or kNoPicture, kNeedsReinit,
// kFatal. Damaged input (an antenna's lost packets) is not fatal: the decoder conceals it.
JNIEXPORT jint JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeDecode(
    JNIEnv* env, jclass, jlong ctx, jobject input, jint size, jint slot, jobject out) {
  Context* c = reinterpret_cast<Context*>(ctx);
  if (c->handle == nullptr) return kFatal;
  uint8_t* in = (uint8_t*)env->GetDirectBufferAddress(input);
  uint8_t* frame = (uint8_t*)env->GetDirectBufferAddress(out);
  if (in == nullptr || frame == nullptr) return kFatal;
  const uint32_t luma = c->stride * c->height;
  const uint32_t chroma = luma / 4;
  if ((jlong)env->GetDirectBufferCapacity(out) < (jlong)(luma + 2 * chroma)) return kFatal;

  jint result = kNoPicture;
  uint32_t pos = 0;
  while (pos < (uint32_t)size) {
    ivd_video_decode_ip_t ip = {};
    ivd_video_decode_op_t op = {};
    ip.u4_size = sizeof(ip);
    ip.e_cmd = IVD_CMD_VIDEO_DECODE;
    ip.u4_ts = (UWORD32)slot;
    ip.pv_stream_buffer = in + pos;
    ip.u4_num_Bytes = (uint32_t)size - pos;
    ip.s_out_buffer.u4_num_bufs = 3;
    ip.s_out_buffer.pu1_bufs[0] = frame;
    ip.s_out_buffer.pu1_bufs[1] = frame + luma;
    ip.s_out_buffer.pu1_bufs[2] = frame + luma + chroma;
    ip.s_out_buffer.u4_min_out_buf_size[0] = luma;
    ip.s_out_buffer.u4_min_out_buf_size[1] = chroma;
    ip.s_out_buffer.u4_min_out_buf_size[2] = chroma;
    op.u4_size = sizeof(op);
    Call(c, &ip, &op);

    if (op.u4_error_code == IMPEG2D_UNSUPPORTED_DIMENSIONS) {
      c->wanted_width = op.u4_pic_wd;
      c->wanted_height = op.u4_pic_ht;
      return kNeedsReinit;
    }
    if ((op.u4_error_code & 0xFF) == IVD_RES_CHANGED) {
      c->wanted_width = op.u4_pic_wd;
      c->wanted_height = op.u4_pic_ht;
      return kNeedsReinit;
    }
    if (op.u4_output_present) result = (jint)op.u4_ts;
    if ((op.u4_error_code >> IVD_FATALERROR) & 1) {
      // Corrupt beyond concealing: start clean at the next picture rather than stop playback.
      ResetDecoder(c);
      return result;
    }
    if (op.u4_num_bytes_consumed == 0) break;
    pos += op.u4_num_bytes_consumed;
    if (op.u4_frame_decoded_flag) break;  // one picture per access unit; trailing bytes are padding
  }
  return result;
}

JNIEXPORT void JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeReset(JNIEnv*, jclass, jlong ctx) {
  Context* c = reinterpret_cast<Context*>(ctx);
  if (c->handle != nullptr) ResetDecoder(c);
}

JNIEXPORT void JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeClose(JNIEnv* env, jclass, jlong ctx) {
  Context* c = reinterpret_cast<Context*>(ctx);
  DeleteDecoder(c);
  if (c->window != nullptr) ANativeWindow_release(c->window);
  if (c->surface != nullptr) env->DeleteGlobalRef(c->surface);
  delete c;
}

// Copies a decoded picture (as nativeDecode wrote it) onto the Surface. 0 on success.
JNIEXPORT jint JNICALL Java_app_tv_player_mpeg2_Mpeg2Decoder_nativeRender(
    JNIEnv* env, jclass, jlong ctx, jobject surface, jobject picture, jint width, jint height, jint stride) {
  Context* c = reinterpret_cast<Context*>(ctx);
  if (c->surface == nullptr || !env->IsSameObject(c->surface, surface)) {
    if (c->window != nullptr) ANativeWindow_release(c->window);
    if (c->surface != nullptr) env->DeleteGlobalRef(c->surface);
    c->window = ANativeWindow_fromSurface(env, surface);
    c->surface = env->NewGlobalRef(surface);
    c->window_width = 0;
  }
  const uint8_t* src = (const uint8_t*)env->GetDirectBufferAddress(picture);
  if (c->window == nullptr || src == nullptr) return -1;
  if (c->window_width != width || c->window_height != height) {
    ANativeWindow_setBuffersGeometry(c->window, width, height, kFormatYv12);
    c->window_width = width;
    c->window_height = height;
  }
  ANativeWindow_Buffer buffer;
  if (ANativeWindow_lock(c->window, &buffer, nullptr) != 0 || buffer.bits == nullptr) return -1;

  // YV12's layout is fixed by Android (rows padded to 16 bytes); the emulator's graphics driver
  // reports a stride of 0 for it, which drew every row over the first (Oct 3).
  if (buffer.stride < buffer.width) buffer.stride = (buffer.width + 15) & ~15;
  const int32_t rows = height < buffer.height ? height : buffer.height;
  const int32_t cols = width < buffer.width ? width : buffer.width;
  uint8_t* dst = (uint8_t*)buffer.bits;
  const uint8_t* y = src;
  for (int32_t r = 0; r < rows; r++) memcpy(dst + r * buffer.stride, y + r * stride, cols);

  // YV12: V plane after Y, then U, each at half the stride rounded up to 16.
  const int32_t dst_uv_stride = ((buffer.stride / 2) + 15) & ~15;
  const int32_t dst_uv_rows = (buffer.height + 1) / 2;
  const int32_t uv_rows = (rows + 1) / 2;
  const int32_t uv_cols = (cols + 1) / 2;
  const int32_t src_uv_stride = stride / 2;
  const uint8_t* u = src + stride * height;
  const uint8_t* v = u + src_uv_stride * (height / 2);
  uint8_t* dst_v = dst + buffer.stride * buffer.height;
  uint8_t* dst_u = dst_v + dst_uv_stride * dst_uv_rows;
  for (int32_t r = 0; r < uv_rows; r++) {
    memcpy(dst_v + r * dst_uv_stride, v + r * src_uv_stride, uv_cols);
    memcpy(dst_u + r * dst_uv_stride, u + r * src_uv_stride, uv_cols);
  }
  return ANativeWindow_unlockAndPost(c->window);
}

}  // extern "C"
