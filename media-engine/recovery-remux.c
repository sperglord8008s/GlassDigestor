// SPDX-License-Identifier: GPL-3.0-only
#define _POSIX_C_SOURCE 200809L
#define _FILE_OFFSET_BITS 64

#include <inttypes.h>
#include <jni.h>
#include <stdio.h>

#include "recovery-avio.h"

enum {
    BYTE_LIMIT = 256 * 1024 * 1024,
    PACKET_LIMIT = 100000,
    PACKET_BYTES = 16 * 1024 * 1024,
    STREAM_LIMIT = 8,
    DEADLINE_MS = 20000
};

typedef struct {
    int fd, error;
    int64_t position, size, written;
    Input *input;
} Output;

typedef struct {
    const char *stage;
    int issue, tracks, empty_tracks, short_tracks, packets, video_packets;
    int64_t packet_bytes;
} RemuxReport;

static int check_output(int fd, const struct stat *source) {
    struct stat dest;
    int access = fcntl(fd, F_GETFL);
    if (access < 0 || (access & O_ACCMODE) != O_WRONLY || (access & O_APPEND)
            || fstat(fd, &dest) != 0 || !S_ISREG(dest.st_mode) || dest.st_size != 0
            || (source->st_dev == dest.st_dev && source->st_ino == dest.st_ino))
        return AVERROR(EINVAL);
    return 0;
}

static int write_output(void *opaque, const uint8_t *data, int bytes) {
    Output *output = opaque;
    if (interrupted(output->input)) return output->error = output->input->error;
    if (bytes > BYTE_LIMIT - output->position || bytes > 2LL * BYTE_LIMIT - output->written)
        return output->error = AVERROR(EFBIG);
    int at = 0;
    while (at < bytes) {
        if (interrupted(output->input)) return output->error = output->input->error;
        ssize_t count = pwrite(output->fd, data + at, (size_t)(bytes - at), output->position + at);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return output->error = AVERROR(count == 0 ? EIO : errno);
        at += (int)count;
    }
    output->position += bytes;
    output->written += bytes;
    if (output->position > output->size) output->size = output->position;
    return bytes;
}

static int64_t seek_output(void *opaque, int64_t offset, int whence) {
    Output *output = opaque;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return output->size;
    int64_t base;
    switch (whence) {
        case SEEK_SET: base = 0; break;
        case SEEK_CUR: base = output->position; break;
        case SEEK_END: base = output->size; break;
        default: return AVERROR(EINVAL);
    }
    if (offset < -base || offset > output->size - base) return AVERROR(EINVAL);
    return output->position = base + offset;
}

static bool supported(const AVCodecParameters *codec) {
    if (codec->extradata_size < 1 || codec->extradata_size > 1024 * 1024) return false;
    if (codec->codec_type == AVMEDIA_TYPE_AUDIO)
        return codec->codec_id == AV_CODEC_ID_AAC && codec->sample_rate > 0;
    return codec->codec_type == AVMEDIA_TYPE_VIDEO && codec->width > 0 && codec->height > 0
            && (codec->codec_id == AV_CODEC_ID_H264 || codec->codec_id == AV_CODEC_ID_HEVC)
            && codec->extradata[0] == 1;
}

static int add_tracks(AVFormatContext *from, AVFormatContext *to) {
    bool video = false;
    for (unsigned i = 0; i < from->nb_streams; i++) {
        const AVStream *track = from->streams[i];
        if (!supported(track->codecpar) || (track->disposition & AV_DISPOSITION_ATTACHED_PIC)
                || track->time_base.num <= 0 || track->time_base.den <= 0)
            return AVERROR(ENOSYS);
        if (track->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) video = true;
        AVStream *stream = avformat_new_stream(to, NULL);
        if (!stream) return AVERROR(ENOMEM);
        int result = avcodec_parameters_copy(stream->codecpar, track->codecpar);
        if (result < 0) return result;
        // The output muxer chooses a valid MP4 tag for the copied configuration.
        stream->codecpar->codec_tag = 0;
        stream->time_base = track->time_base;
        stream->disposition = track->disposition;
    }
    return video ? 0 : AVERROR(ENOSYS);
}

static int copy_packets(Input *input, AVFormatContext *from, AVFormatContext *to, RemuxReport *report) {
    AVPacket *packet = av_packet_alloc();
    if (!packet) return AVERROR(ENOMEM);
    int counts[STREAM_LIMIT] = {0};
    int64_t last_dts[STREAM_LIMIT] = {0};
    int result = 0;
    report->stage = "read-packet";
    for (;;) {
        if (interrupted(input)) {
            result = input->error;
            break;
        }
        int rc = av_read_frame(from, packet);
        if (input->error) {
            result = input->error;
            break;
        }
        if (rc < 0) {
            if (rc != AVERROR_EOF) report->issue = rc;
            break;
        }
        int track = packet->stream_index;
        if (track < 0 || track >= report->tracks || packet->pos < 0 || packet->pos > input->size
                || packet->size <= 0 || packet->size > input->size - packet->pos
                || (packet->flags & AV_PKT_FLAG_CORRUPT) || packet->dts == AV_NOPTS_VALUE
                || packet->pts == AV_NOPTS_VALUE
                || av_packet_get_side_data(packet, AV_PKT_DATA_NEW_EXTRADATA, NULL)
                || av_packet_get_side_data(packet, AV_PKT_DATA_ENCRYPTION_INFO, NULL)) {
            report->issue = AVERROR_INVALIDDATA;
            break;
        }
        if (report->packets == PACKET_LIMIT || packet->size > PACKET_BYTES) {
            report->issue = AVERROR(EFBIG);
            break;
        }
        bool video = from->streams[track]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO;
        av_packet_rescale_ts(packet, from->streams[track]->time_base, to->streams[track]->time_base);
        if ((video && counts[track] == 0 && !(packet->flags & AV_PKT_FLAG_KEY))
                || (counts[track] > 0 && packet->dts <= last_dts[track])) {
            report->issue = AVERROR_INVALIDDATA;
            break;
        }

        int packet_size = packet->size;
        last_dts[track] = packet->dts;
        packet->pos = -1;
        report->stage = "write-packet";
        result = av_interleaved_write_frame(to, packet);
        if (result < 0) break;
        counts[track]++;
        report->packets++;
        report->packet_bytes += packet_size;
        if (video) report->video_packets++;
        report->stage = "read-packet";
    }
    av_packet_free(&packet);
    if (result < 0) return result;
    for (int i = 0; i < report->tracks; i++) {
        if (counts[i] == 0) report->empty_tracks++;
        if (from->streams[i]->nb_frames > counts[i]) report->short_tracks++;
    }
    if (!report->issue && (report->empty_tracks || report->short_tracks)) report->issue = AVERROR_INVALIDDATA;
    return report->video_packets > 0 ? 0 : AVERROR_INVALIDDATA;
}

static int begin_mp4(AVFormatContext *to, Output *output, AVIOContext **io) {
    *io = make_io(output, true, NULL, write_output, seek_output);
    if (!*io) return AVERROR(ENOMEM);
    to->pb = *io;
    to->flags |= AVFMT_FLAG_CUSTOM_IO;
    to->flags &= ~AVFMT_FLAG_AUTO_BSF;
    to->io_open = reject_external_io;
    to->avoid_negative_ts = AVFMT_AVOID_NEG_TS_DISABLED;
    to->max_interleave_delta = 1000000;
    return avformat_write_header(to, NULL);
}

static int finish_mp4(AVFormatContext *to, Output *output) {
    int result = av_write_trailer(to);
    if (result < 0) return result;
    avio_flush(to->pb);
    if (to->pb->error < 0) return to->pb->error;
    struct stat info;
    if (output->size <= 0 || fstat(output->fd, &info) != 0 || info.st_size != output->size)
        return AVERROR(EIO);
    return 0;
}

static int remux(Input *input, Output *output, RemuxReport *report) {
    report->stage = "input";
    struct stat info;
    int result = check_input(input, &info, BYTE_LIMIT, DEADLINE_MS);
    if (result < 0) return result;
    report->stage = "output";
    result = check_output(output->fd, &info);
    if (result < 0) return result;
    report->stage = "engine";
    const AVInputFormat *demuxer = av_find_input_format("mov");
    if (!matching_versions() || !demuxer) return AVERROR(ENOSYS);

    AVFormatContext *from = NULL, *to = NULL;
    AVIOContext *read_io = NULL, *write_io = NULL;
    report->stage = "demux-header";
    // MOV's external data references default off. The shared AVIO also blocks every secondary open.
    result = open_input(&from, &read_io, input, demuxer, STREAM_LIMIT,
            AVFMT_FLAG_NOPARSE | AVFMT_FLAG_NOFILLIN, NULL);
    if (result < 0) goto done;
    if (from->nb_streams == 0 || from->nb_streams > STREAM_LIMIT) {
        result = AVERROR_INVALIDDATA;
        goto done;
    }
    report->tracks = (int)from->nb_streams;

    report->stage = "tracks";
    result = avformat_alloc_output_context2(&to, NULL, "mp4", NULL);
    if (result < 0) goto done;
    result = add_tracks(from, to);
    if (result < 0) goto done;
    report->stage = "mux-header";
    result = begin_mp4(to, output, &write_io);
    if (result < 0) goto done;
    result = copy_packets(input, from, to, report);
    if (result < 0) goto done;
    report->stage = "mux-trailer";
    result = finish_mp4(to, output);

done:
    avformat_close_input(&from);
    avformat_free_context(to);
    free_io(&read_io);
    free_io(&write_io);
    return output->error ? output->error : input->error ? input->error : result;
}

JNIEXPORT jstring JNICALL Java_org_diemobile_RecoveryDecodeEngine_remuxMp4Fd(
        JNIEnv *env, jclass type, jint source_fd, jint output_fd, jlong offset, jlong bytes) {
    (void)type;
    Input input = {.fd = source_fd, .start = offset, .size = bytes};
    Output output = {.fd = output_fd, .input = &input};
    RemuxReport report = {0};
    int level = av_log_get_level();
    av_log_set_level(AV_LOG_QUIET);
    int result = remux(&input, &output, &report);
    av_log_set_level(level);

    int diagnostic = result < 0 ? result : report.issue;
    char message[AV_ERROR_MAX_STRING_SIZE];
    describe_error(diagnostic, message);
    char json[1536];
    int n = snprintf(json, sizeof(json),
            "{\"ok\":%s,\"remuxStatus\":\"%s\",\"strategy\":\"mp4-packet-copy\","
            "\"sourceOffset\":%" PRId64 ",\"sourceBytes\":%" PRId64 ",\"readBytes\":%" PRId64 ","
            "\"outputBytes\":%" PRId64 ",\"packetBytes\":%" PRId64 ",\"packets\":%d,\"videoPackets\":%d,"
            "\"tracks\":%d,\"emptyTracks\":%d,\"shortTracks\":%d,"
            "\"failureStage\":\"%s\",\"avError\":%d,\"error\":\"%s\","
            "\"limits\":{\"inputBytes\":%d,\"outputBytes\":%d,\"packets\":%d,\"packetBytes\":%d,\"deadlineMs\":%d}}",
            result == 0 ? "true" : "false", result < 0 ? "failed" : report.issue ? "partial" : "complete",
            input.start, input.size, input.read_bytes, result == 0 ? output.size : 0, report.packet_bytes,
            report.packets, report.video_packets, report.tracks, report.empty_tracks, report.short_tracks,
            result < 0 ? report.stage : report.issue ? "read-packet" : "", diagnostic, message,
            BYTE_LIMIT, BYTE_LIMIT, PACKET_LIMIT, PACKET_BYTES, DEADLINE_MS);
    return n >= 0 && (size_t)n < sizeof(json) ? (*env)->NewStringUTF(env, json) : NULL;
}

static int read_exact(Input *input, uint8_t *data, int bytes) {
    while (bytes > 0) {
        int n = read_range(input, data, bytes);
        if (n < 0) return n;
        data += n;
        bytes -= n;
    }
    return 0;
}

// Only the supplied Annex B SPS/PPS prefix goes into the MP4 configuration.
static bool parameter_prefix(const uint8_t *data, int size) {
    bool sps = false, pps = false;
    int at = 0;
    while (at + 5 < size) {
        if (data[at] || data[at+1] || data[at+2] || data[at+3] != 1) return false;
        int type = data[at+4] & 31;
        if (type == 7 && !pps) sps = true;
        else if (type == 8 && sps) pps = true;
        else return false;
        at += 5;
        while (at + 3 < size && (data[at] || data[at+1] || data[at+2] || data[at+3] != 1)) at++;
        if (at + 3 >= size) return pps;
    }
    return false;
}

int write_timed_avc(Input *input, int fd, AvcTimeline *map, int width, int height, int count) {
    map->stage = "output";
    struct stat info;
    if (fstat(input->fd, &info) != 0 || info.st_size != input->size || check_output(fd, &info) < 0)
        return AVERROR(EINVAL);
    map->stage = "frame-rate";
    if (map->rate.num <= 0 || map->rate.den <= 0 || map->rate.num > 1000000
            || map->rate.num < map->rate.den || map->rate.num > 240LL * map->rate.den)
        return AVERROR(EINVAL);
    map->stage = "configuration";
    if (map->prefix < 12 || map->prefix > 66560 || map->prefix >= map->packets[0].bytes)
        return AVERROR(EINVAL);

    Output output = {.fd = fd, .input = input};
    AVIOContext *io = NULL;
    AVFormatContext *to = NULL;
    AVPacket *packet = NULL;
    int result = avformat_alloc_output_context2(&to, NULL, "mp4", NULL);
    if (result < 0) goto done;
    result = AVERROR(ENOMEM);
    AVStream *stream = avformat_new_stream(to, NULL);
    if (!stream) goto done;
    AVRational tick = av_inv_q(map->rate);
    stream->time_base = tick;
    stream->avg_frame_rate = map->rate;
    AVCodecParameters *codec = stream->codecpar;
    codec->codec_type = AVMEDIA_TYPE_VIDEO;
    codec->codec_id = AV_CODEC_ID_H264;
    codec->width = width;
    codec->height = height;
    codec->sample_aspect_ratio = stream->sample_aspect_ratio = map->aspect;
    codec->extradata_size = map->prefix;
    codec->extradata = av_mallocz(map->prefix + AV_INPUT_BUFFER_PADDING_SIZE);
    packet = av_packet_alloc();
    if (!codec->extradata || !packet) goto done;

    // The strict decoder accounted for the entire input. Read the same bytes
    // again under the original deadline and read budget, in decode order.
    input->position = 0;
    result = read_exact(input, codec->extradata, map->prefix);
    if (result < 0) goto done;
    if (!parameter_prefix(codec->extradata, map->prefix)) {
        result = AVERROR_INVALIDDATA;
        goto done;
    }
    map->stage = "mux-header";
    result = begin_mp4(to, &output, &io);
    if (result < 0) goto done;
    map->stage = "write-packet";
    for (int i = 0; i < count; i++) {
        AvcPacket sample = map->packets[i];
        int bytes = sample.bytes - (i == 0 ? map->prefix : 0);
        if (sample.display < 0 || bytes < 5) {
            result = AVERROR_INVALIDDATA;
            goto done;
        }
        result = av_new_packet(packet, bytes);
        if (result < 0) goto done;
        result = read_exact(input, packet->data, bytes);
        if (result < 0) goto done;
        if (packet->data[0] || packet->data[1] || packet->data[2] || packet->data[3] != 1) {
            result = AVERROR_INVALIDDATA;
            goto done;
        }
        // Keep PTS >= DTS for every packet. MP4 edit lists shift the decode
        // preroll so that the first displayed picture is at time zero.
        packet->dts = i - map->delay;
        packet->pts = sample.display;
        packet->duration = 1;
        if (sample.key) packet->flags |= AV_PKT_FLAG_KEY;
        av_packet_rescale_ts(packet, tick, stream->time_base);
        result = av_interleaved_write_frame(to, packet);
        if (result < 0) goto done;
    }
    map->stage = "mux-trailer";
    result = finish_mp4(to, &output);
    if (result == 0 && !output.error && !input->error) map->output_bytes = output.size;
done:
    av_packet_free(&packet);
    avformat_free_context(to);
    free_io(&io);
    return output.error ? output.error : input->error ? input->error : result;
}
