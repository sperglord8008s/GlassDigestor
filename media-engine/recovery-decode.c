// SPDX-License-Identifier: GPL-3.0-only
#define _POSIX_C_SOURCE 200809L
#define _FILE_OFFSET_BITS 64

#include <inttypes.h>
#include <jni.h>
#include <stdio.h>

#include <libavutil/pixdesc.h>

#include "recovery-avio.h"

enum {
    INPUT_LIMIT = 64 * 1024 * 1024,
    READ_LIMIT = 2 * INPUT_LIMIT,
    PACKET_LIMIT = 24000,
    PACKET_SIZE_LIMIT = 4 * 1024 * 1024,
    FRAME_LIMIT = 12000,
    PIXEL_LIMIT = 16 * 1024 * 1024,
    DEADLINE_MS = 20000
};

typedef struct {
    const char *stage;
    int packets, frames, width, height, sample_rate, channels;
    int64_t packet_bytes, samples;
    bool layout_changed;
} DecodeReport;

static enum AVPixelFormat software_format(AVCodecContext *decoder, const enum AVPixelFormat *formats) {
    (void)decoder;
    for (; *formats != AV_PIX_FMT_NONE; formats++) {
        const AVPixFmtDescriptor *format = av_pix_fmt_desc_get(*formats);
        if (format && !(format->flags & AV_PIX_FMT_FLAG_HWACCEL)) return *formats;
    }
    return AV_PIX_FMT_NONE;
}

static int drain(AVCodecContext *decoder, AVFrame *frame, Input *input, DecodeReport *report,
                 bool flushing) {
    for (;;) {
        if (interrupted(input)) return input->error;
        int rc = avcodec_receive_frame(decoder, frame);
        if (rc == AVERROR_EOF || (rc == AVERROR(EAGAIN) && !flushing)) return 0;
        if (rc < 0) return rc;
        if (report->frames == FRAME_LIMIT) return AVERROR(EFBIG);
        if ((frame->flags & AV_FRAME_FLAG_CORRUPT) || frame->decode_error_flags)
            return AVERROR_INVALIDDATA;
        if (report->frames == 0) {
            report->width = frame->width;
            report->height = frame->height;
            report->sample_rate = frame->sample_rate;
            report->channels = frame->ch_layout.nb_channels;
        } else if (frame->width != report->width || frame->height != report->height
                || frame->sample_rate != report->sample_rate
                || frame->ch_layout.nb_channels != report->channels) {
            report->layout_changed = true;
        }
        report->frames++;
        report->samples += frame->nb_samples;
        av_frame_unref(frame);
    }
}

static int decode(Input *input, DecodeReport *report, bool audio) {
    report->stage = "input";
    struct stat info;
    int result = check_input(input, &info, INPUT_LIMIT, DEADLINE_MS);
    if (result < 0) return result;

    report->stage = "engine";
    if (!matching_versions()) return AVERROR(ENOSYS);
    const char *name = audio ? "aac" : "h264";
    const AVInputFormat *demuxer = av_find_input_format(name);
    const AVCodec *codec = avcodec_find_decoder_by_name(name);
    if (!demuxer || !codec) return AVERROR(ENOSYS);

    result = AVERROR(ENOMEM);
    AVFormatContext *format = NULL;
    AVCodecContext *decoder = avcodec_alloc_context3(codec);
    AVPacket *packet = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    AVIOContext *io = NULL;
    if (!decoder || !packet || !frame) goto done;
    report->stage = "demux-header";
    result = open_input(&format, &io, input, demuxer, 1, 0, NULL);
    if (result < 0) goto done;
    if (format->nb_streams != 1 || format->streams[0]->codecpar->codec_id != codec->id) {
        result = AVERROR_INVALIDDATA;
        goto done;
    }

    report->stage = "decoder-setup";
    result = avcodec_parameters_to_context(decoder, format->streams[0]->codecpar);
    if (result < 0) goto done;
    decoder->thread_count = 1;
    decoder->get_format = software_format;
    decoder->max_pixels = PIXEL_LIMIT;
    decoder->err_recognition = AV_EF_CRCCHECK | AV_EF_BITSTREAM | AV_EF_BUFFER | AV_EF_EXPLODE;
    result = avcodec_open2(decoder, codec, NULL);
    if (result < 0) goto done;

    for (;;) {
        report->stage = "demux-packet";
        if (interrupted(input)) goto done;
        result = av_read_frame(format, packet);
        if (result == AVERROR_EOF) break;
        if (result < 0 || input->error) goto done;
        if (packet->stream_index != 0 || packet->size <= 0 || (packet->flags & AV_PKT_FLAG_CORRUPT)) {
            result = AVERROR_INVALIDDATA;
            goto done;
        }
        if (report->packets == PACKET_LIMIT || packet->size > PACKET_SIZE_LIMIT) {
            result = AVERROR(EFBIG);
            goto done;
        }
        report->packets++;
        report->packet_bytes += packet->size;
        report->stage = "decode-packet";
        result = avcodec_send_packet(decoder, packet);
        av_packet_unref(packet);
        if (result < 0) goto done;
        result = drain(decoder, frame, input, report, false);
        if (result < 0) goto done;
    }

    if (input->error) goto done;
    report->stage = "flush-decoder";
    result = avcodec_send_packet(decoder, NULL);
    if (result < 0) goto done;
    result = drain(decoder, frame, input, report, true);
    if (result == 0 && report->frames == 0) result = AVERROR_INVALIDDATA;
    if (result == 0 && report->packet_bytes != input->size) {
        report->stage = "packet-coverage";
        result = AVERROR_INVALIDDATA;
    }

done:
    av_frame_free(&frame);
    av_packet_free(&packet);
    avcodec_free_context(&decoder);
    avformat_close_input(&format);
    free_io(&io);
    return input->error ? input->error : result;
}

JNIEXPORT jstring JNICALL Java_org_diemobile_RecoveryDecodeEngine_decodeFd(
        JNIEnv *env, jclass type, jint fd, jlong offset, jlong bytes, jboolean audio) {
    (void)type;
    Input input = {.fd = fd, .start = offset, .size = bytes};
    DecodeReport report = {0};
    // FFmpeg diagnostics are reduced to a bounded stage and error below. This worker
    // serializes native calls, and the prior runtime log level is restored.
    int log_level = av_log_get_level();
    av_log_set_level(AV_LOG_QUIET);
    int error = decode(&input, &report, audio);
    av_log_set_level(log_level);

    char message[AV_ERROR_MAX_STRING_SIZE];
    describe_error(error, message);
    char json[2048];
    int n = snprintf(json, sizeof(json),
            "{\"ok\":%s,\"decodeStatus\":\"%s\",\"decoder\":\"%s\","
            "\"libavcodecVersion\":%u,\"sourceOffset\":%" PRId64 ",\"sourceBytes\":%" PRId64 ","
            "\"readBytes\":%" PRId64 ",\"packetBytes\":%" PRId64 ",\"packets\":%d,"
            "\"frames\":%d,\"audioSamplesPerChannel\":%" PRId64 ",\"initialSampleRateHz\":%d,"
            "\"initialChannelCount\":%d,\"initialWidth\":%d,\"initialHeight\":%d,\"layoutChanged\":%s,"
            "\"limits\":{\"inputBytes\":%d,\"readBytes\":%d,\"packetBytes\":%d,\"packets\":%d,"
            "\"frames\":%d,\"pixelsPerFrame\":%d,\"deadlineMs\":%d},"
            "\"failureStage\":\"%s\",\"avError\":%d,\"error\":\"%s\"}",
            error == 0 ? "true" : "false", error == 0 ? "complete" : report.frames ? "partial" : "failed",
            audio ? "aac" : "h264", avcodec_version(), input.start, input.size,
            input.read_bytes, report.packet_bytes, report.packets, report.frames, report.samples,
            report.sample_rate, report.channels, report.width, report.height,
            report.layout_changed ? "true" : "false", INPUT_LIMIT, READ_LIMIT, PACKET_SIZE_LIMIT,
            PACKET_LIMIT, FRAME_LIMIT, PIXEL_LIMIT, DEADLINE_MS, error == 0 ? "" : report.stage, error, message);
    return n >= 0 && (size_t)n < sizeof(json) ? (*env)->NewStringUTF(env, json) : NULL;
}
