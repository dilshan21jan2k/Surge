/* Looks into videos and songs with FFmpeg's readers, for engine/stream/Media.kt. Built by tools/media_library.sh.
 * The bytes come from Java (Media.Source), so it works the same for a file on the disk and for a link. */
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/display.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>

#define NAME(f) Java_com_surge_dm_engine_stream_Media_##f
#define CHUNK 65536

typedef struct {
    JNIEnv *env; jobject source; jmethodID read; jlong size, pos; jbyteArray buf;
    AVIOContext *io; AVFormatContext *f; AVCodecContext *c; int stream;
    AVPacket *pkt; AVFrame *frame; SwrContext *swr; int rate, channels, ended; double at;
} Media;

static int read_bytes(void *o, uint8_t *to, int n) {
    Media *m = o; JNIEnv *e = m->env;
    if (n > CHUNK) n = CHUNK;
    if (m->size >= 0 && m->pos >= m->size) return AVERROR_EOF;
    jint got = (*e)->CallIntMethod(e, m->source, m->read, m->pos, m->buf, (jint) n);
    if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); return AVERROR(EIO); }
    if (got <= 0) return AVERROR_EOF;
    (*e)->GetByteArrayRegion(e, m->buf, 0, got, (jbyte *) to);
    m->pos += got;
    return got;
}

static int64_t seek_to(void *o, int64_t to, int how) {
    Media *m = o;
    if (how & AVSEEK_SIZE) return m->size >= 0 ? m->size : AVERROR(ENOSYS);
    how &= ~AVSEEK_FORCE;
    int64_t p = how == SEEK_CUR ? m->pos + to : how == SEEK_END ? (m->size < 0 ? -1 : m->size + to) : to;
    if (p < 0) return AVERROR(EINVAL);
    return m->pos = p;
}

static void drop(JNIEnv *env, Media *m) {
    if (!m) return;
    m->env = env;
    av_packet_free(&m->pkt); av_frame_free(&m->frame); swr_free(&m->swr); avcodec_free_context(&m->c);
    if (m->f) avformat_close_input(&m->f);
    if (m->io) { av_freep(&m->io->buffer); avio_context_free(&m->io); }
    if (m->source) (*env)->DeleteGlobalRef(env, m->source);
    if (m->buf) (*env)->DeleteGlobalRef(env, m->buf);
    av_free(m);
}

JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *env, jclass k, jobject source, jlong size) {
    Media *m = av_mallocz(sizeof *m);
    if (!m) return 0;
    av_log_set_level(AV_LOG_QUIET);
    m->env = env; m->stream = -1; m->size = size;
    m->source = (*env)->NewGlobalRef(env, source);
    m->read = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, source), "read", "(J[BI)I");
    jbyteArray b = (*env)->NewByteArray(env, CHUNK);
    m->buf = b ? (*env)->NewGlobalRef(env, b) : NULL;
    m->pkt = av_packet_alloc(); m->frame = av_frame_alloc();
    uint8_t *buffer = av_malloc(CHUNK);
    if (!m->read || !m->buf || !m->pkt || !m->frame || !buffer) { av_free(buffer); drop(env, m); return 0; }
    m->io = avio_alloc_context(buffer, CHUNK, 0, m, read_bytes, NULL, seek_to);
    m->f = avformat_alloc_context();
    m->f->pb = m->io; m->f->flags |= AVFMT_FLAG_CUSTOM_IO;
    m->f->probesize = 4 << 20; m->f->max_analyze_duration = 4 * AV_TIME_BASE;
    if (avformat_open_input(&m->f, NULL, NULL, NULL) < 0 || avformat_find_stream_info(m->f, NULL) < 0) { drop(env, m); return 0; }
    return (jlong) (intptr_t) m;
}

JNIEXPORT void JNICALL NAME(close)(JNIEnv *env, jclass k, jlong h) { drop(env, (Media *) (intptr_t) h); }

/* How long it is, in milliseconds; 0 if that isn't known. */
JNIEXPORT jlong JNICALL NAME(length)(JNIEnv *env, jclass k, jlong h) {
    Media *m = (Media *) (intptr_t) h;
    return m->f->duration > 0 ? m->f->duration / 1000 : 0;
}

/* The picture that a song or a film carries with it, as the image file it is. */
JNIEXPORT jbyteArray JNICALL NAME(cover)(JNIEnv *env, jclass k, jlong h) {
    Media *m = (Media *) (intptr_t) h;
    for (unsigned i = 0; i < m->f->nb_streams; i++) {
        AVStream *s = m->f->streams[i];
        const uint8_t *data = NULL; int n = 0;
        if (s->disposition & AV_DISPOSITION_ATTACHED_PIC) { data = s->attached_pic.data; n = s->attached_pic.size; }
        else if (s->codecpar->codec_type == AVMEDIA_TYPE_ATTACHMENT) {
            AVDictionaryEntry *t = av_dict_get(s->metadata, "mimetype", NULL, 0);
            if (t && !strncmp(t->value, "image/", 6)) { data = s->codecpar->extradata; n = s->codecpar->extradata_size; }
        }
        if (data && n > 0) {
            jbyteArray a = (*env)->NewByteArray(env, n);
            if (a) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *) data);
            return a;
        }
    }
    return NULL;
}

static int start(Media *m, enum AVMediaType type) {
    if (m->c) return m->c->codec_type == type ? 0 : -1;
    const AVCodec *codec = NULL;
    int i = av_find_best_stream(m->f, type, -1, -1, &codec, 0);
    if (i < 0 || !codec || m->f->streams[i]->disposition & AV_DISPOSITION_ATTACHED_PIC) return -1;
    AVCodecContext *c = avcodec_alloc_context3(codec);
    if (!c) return -1;
    c->thread_count = type == AVMEDIA_TYPE_VIDEO ? 2 : 1;
    if (avcodec_parameters_to_context(c, m->f->streams[i]->codecpar) < 0 || avcodec_open2(c, codec, NULL) < 0) { avcodec_free_context(&c); return -1; }
    m->c = c; m->stream = i;
    for (unsigned n = 0; n < m->f->nb_streams; n++) if ((int) n != i) m->f->streams[n]->discard = AVDISCARD_ALL;
    return 0;
}

/* The next decoded piece into m->frame. 0: there; otherwise nothing comes any more. */
static int next_frame(Media *m, int budget) {
    int damaged = 0;
    while (budget-- > 0) {
        int r = avcodec_receive_frame(m->c, m->frame);
        if (r == 0) return 0;
        if (r != AVERROR(EAGAIN)) return -1;
        if (m->ended) return -1;
        r = av_read_frame(m->f, m->pkt);
        if (r < 0) { m->ended = 1; avcodec_send_packet(m->c, NULL); continue; }
        if (m->pkt->stream_index == m->stream) {
            if (m->pkt->pts != AV_NOPTS_VALUE) m->at = m->pkt->pts * av_q2d(m->f->streams[m->stream]->time_base);
            r = avcodec_send_packet(m->c, m->pkt);
            if (r < 0 && r != AVERROR(EAGAIN) && ++damaged > 100) { av_packet_unref(m->pkt); return -1; }
        }
        av_packet_unref(m->pkt);
    }
    return -1;
}

/* The key frame at or before [ms], no side longer than [side]. Width, height, then the pixels as ARGB. */
JNIEXPORT jintArray JNICALL NAME(frame)(JNIEnv *env, jclass k, jlong h, jlong ms, jint side) {
    Media *m = (Media *) (intptr_t) h;
    m->env = env;
    if (start(m, AVMEDIA_TYPE_VIDEO) < 0) return NULL;
    m->c->skip_frame = AVDISCARD_NONKEY;
    AVStream *s = m->f->streams[m->stream];
    int64_t t = av_rescale_q(ms, (AVRational) {1, 1000}, s->time_base) + (s->start_time != AV_NOPTS_VALUE ? s->start_time : 0);
    if (av_seek_frame(m->f, m->stream, t, AVSEEK_FLAG_BACKWARD) < 0 && ms > 0) return NULL;
    avcodec_flush_buffers(m->c); m->ended = 0;
    if (next_frame(m, 4000) < 0) return NULL;
    AVFrame *f = m->frame;
    AVRational sar = av_guess_sample_aspect_ratio(m->f, s, f);
    double w = f->width * (sar.num > 0 && sar.den > 0 ? av_q2d(sar) : 1), ht = f->height, scale = side / (w > ht ? w : ht);
    if (scale > 1) scale = 1;
    int W = (int) (w * scale + .5), H = (int) (ht * scale + .5);
    if (W < 1) W = 1;
    if (H < 1) H = 1;
    int turn = 0;
    for (int i = 0; i < s->codecpar->nb_coded_side_data; i++) if (s->codecpar->coded_side_data[i].type == AV_PKT_DATA_DISPLAYMATRIX) {
        double a = av_display_rotation_get((const int32_t *) s->codecpar->coded_side_data[i].data);
        if (a == a) turn = ((int) (-a / 90 + (a > 0 ? -.5 : .5)) % 4 + 4) % 4;
    }
    struct SwsContext *sws = sws_getContext(f->width, f->height, f->format, W, H, AV_PIX_FMT_BGRA, SWS_BILINEAR, NULL, NULL, NULL);
    if (!sws) return NULL;
    jintArray out = NULL;
    uint32_t *px = av_malloc((size_t) W * H * 4 + 64);
    if (px) {
        uint8_t *to[4] = {(uint8_t *) px}; int line[4] = {W * 4};
        sws_scale(sws, (const uint8_t *const *) f->data, f->linesize, 0, f->height, to, line);
        out = (*env)->NewIntArray(env, 2 + W * H);
        jint *a = out ? (*env)->GetIntArrayElements(env, out, NULL) : NULL;
        if (a) {
            int TW = turn % 2 ? H : W, TH = turn % 2 ? W : H;
            a[0] = TW; a[1] = TH;
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
                int X = turn == 0 ? x : turn == 1 ? H - 1 - y : turn == 2 ? W - 1 - x : y, Y = turn == 0 ? y : turn == 1 ? x : turn == 2 ? H - 1 - y : W - 1 - x;
                a[2 + Y * TW + X] = (jint) (px[y * W + x] | 0xff000000u);
            }
            (*env)->ReleaseIntArrayElements(env, out, a, 0);
        }
        av_free(px);
    }
    sws_freeContext(sws);
    av_frame_unref(f);
    return out;
}

/* The sound's samples per second and channels (at most two), or null if there is no sound. */
JNIEXPORT jintArray JNICALL NAME(sound)(JNIEnv *env, jclass k, jlong h) {
    Media *m = (Media *) (intptr_t) h;
    m->env = env;
    if (start(m, AVMEDIA_TYPE_AUDIO) < 0 || m->c->sample_rate <= 0) return NULL;
    m->rate = m->c->sample_rate; m->channels = m->c->ch_layout.nb_channels == 1 ? 1 : 2;
    jint v[2] = {m->rate, m->channels};
    jintArray a = (*env)->NewIntArray(env, 2);
    if (a) (*env)->SetIntArrayRegion(env, a, 0, 2, v);
    return a;
}

/* The next samples, left and right in turns; null at the end. */
JNIEXPORT jshortArray JNICALL NAME(samples)(JNIEnv *env, jclass k, jlong h) {
    Media *m = (Media *) (intptr_t) h;
    m->env = env;
    for (;;) {
        int last = next_frame(m, 100000) < 0;
        AVFrame *f = last ? NULL : m->frame;
        if (last && !m->swr) return NULL;
        if (f) {
            /* The same rate and channels all the way through, whatever the file does in between. */
            AVChannelLayout to; av_channel_layout_default(&to, m->channels);
            if (!m->swr) {
                if (f->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&f->ch_layout, f->ch_layout.nb_channels);
                if (swr_alloc_set_opts2(&m->swr, &to, AV_SAMPLE_FMT_S16, m->rate, &f->ch_layout, f->format, f->sample_rate, 0, NULL) < 0 || swr_init(m->swr) < 0) { swr_free(&m->swr); return NULL; }
            }
        }
        int room = swr_get_out_samples(m->swr, f ? f->nb_samples : 0) + 32;
        int16_t *pcm = av_malloc((size_t) room * m->channels * 2);
        if (!pcm) return NULL;
        uint8_t *out[1] = {(uint8_t *) pcm};
        int n = swr_convert(m->swr, out, room, f ? (const uint8_t **) f->extended_data : NULL, f ? f->nb_samples : 0);
        if (f) av_frame_unref(f);
        jshortArray a = NULL;
        if (n > 0 && (a = (*env)->NewShortArray(env, n * m->channels))) (*env)->SetShortArrayRegion(env, a, 0, n * m->channels, pcm);
        av_free(pcm);
        if (a || last) return a;
    }
}

/* Where the reading is, in milliseconds. */
JNIEXPORT jlong JNICALL NAME(at)(JNIEnv *env, jclass k, jlong h) { return (jlong) (((Media *) (intptr_t) h)->at * 1000); }
