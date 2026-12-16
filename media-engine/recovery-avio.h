// SPDX-License-Identifier: GPL-3.0-only
#ifndef GLASS_RECOVER_AVIO_H
#define GLASS_RECOVER_AVIO_H

#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/mem.h>

typedef struct {
    int fd, error;
    int64_t start, size, position, read_bytes, read_limit, deadline;
} Input;

// Decode-order packet sizes and the display ordinal returned by the AVC decoder.
// The source for this path is the exact, private Annex B derivative.
typedef struct {
    int bytes, display;
    bool key;
} AvcPacket;

typedef struct {
    AvcPacket *packets;
    AVRational rate, aspect;
    int prefix, fps_override, delay, reordered;
    int64_t output_bytes;
    int error;
    const char *stage;
} AvcTimeline;

int write_timed_avc(Input *input, int fd, AvcTimeline *timeline, int width, int height, int count);

static int64_t now_ms(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

static int interrupted(void *opaque) {
    Input *input = opaque;
    int64_t now = now_ms();
    if (now < 0 || now >= input->deadline) input->error = AVERROR(ETIMEDOUT);
    return input->error != 0;
}

static int read_range(void *opaque, uint8_t *buffer, int count) {
    Input *input = opaque;
    if (interrupted(input)) return input->error;
    int64_t remaining = input->size - input->position;
    if (remaining == 0) return AVERROR_EOF;
    if (count > remaining) count = (int)remaining;
    if (count > input->read_limit - input->read_bytes) return input->error = AVERROR(EFBIG);
    ssize_t read;
    do {
        read = pread(input->fd, buffer, (size_t)count, input->start + input->position);
    } while (read < 0 && errno == EINTR && !interrupted(input));
    if (input->error) return input->error;
    if (read <= 0) return input->error = AVERROR(read == 0 ? EIO : errno);
    input->position += read;
    input->read_bytes += read;
    return (int)read;
}

static int64_t seek_range(void *opaque, int64_t offset, int whence) {
    Input *input = opaque;
    if (interrupted(input)) return input->error;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return input->size;
    int64_t base;
    switch (whence) {
        case SEEK_SET: base = 0; break;
        case SEEK_CUR: base = input->position; break;
        case SEEK_END: base = input->size; break;
        default: return AVERROR(EINVAL);
    }
    if (offset < -base || offset > input->size - base) return AVERROR(EINVAL);
    return input->position = base + offset;
}

static int reject_external_io(AVFormatContext *format, AVIOContext **io, const char *url,
                              int flags, AVDictionary **options) {
    (void)format;
    (void)io;
    (void)url;
    (void)flags;
    (void)options;
    return AVERROR(EACCES);
}

static int check_input(Input *input, struct stat *info, int64_t limit, int64_t deadline_ms) {
    int access = fcntl(input->fd, F_GETFL);
    if (access < 0 || (access & O_ACCMODE) != O_RDONLY || fstat(input->fd, info) != 0
            || !S_ISREG(info->st_mode) || input->start < 0 || input->start > info->st_size
            || input->size <= 0 || input->size > info->st_size - input->start)
        return AVERROR(EINVAL);
    if (input->size > limit) return AVERROR(EFBIG);
    int64_t now = now_ms();
    if (now < 0) return AVERROR(EIO);
    input->deadline = now + deadline_ms;
    input->read_limit = 2 * limit;
    return 0;
}

static bool matching_versions(void) {
    return avformat_version() == LIBAVFORMAT_VERSION_INT && avcodec_version() == LIBAVCODEC_VERSION_INT
            && avutil_version() == LIBAVUTIL_VERSION_INT;
}

static AVIOContext *make_io(void *state, bool write,
        int (*read_packet)(void *, uint8_t *, int), int (*write_packet)(void *, const uint8_t *, int),
        int64_t (*seek)(void *, int64_t, int)) {
    enum { BUFFER_SIZE = 32768 };
    uint8_t *buffer = av_malloc(BUFFER_SIZE);
    if (!buffer) return NULL;
    AVIOContext *io = avio_alloc_context(buffer, BUFFER_SIZE, write, state, read_packet, write_packet, seek);
    if (!io) av_free(buffer);
    return io;
}

static void free_io(AVIOContext **io) {
    if (*io) av_freep(&(*io)->buffer);
    avio_context_free(io);
}

static int open_input(AVFormatContext **format, AVIOContext **io, Input *input,
        const AVInputFormat *demuxer, int max_streams, int flags, AVDictionary **options) {
    *format = avformat_alloc_context();
    *io = make_io(input, false, read_range, NULL, seek_range);
    if (!*format || !*io) return AVERROR(ENOMEM);
    (*format)->protocol_whitelist = av_strdup("");
    if (!(*format)->protocol_whitelist) return AVERROR(ENOMEM);
    (*format)->pb = *io;
    (*format)->flags |= AVFMT_FLAG_CUSTOM_IO | flags;
    (*format)->io_open = reject_external_io;
    (*format)->max_streams = max_streams;
    (*format)->interrupt_callback = (AVIOInterruptCB){interrupted, input};
    return avformat_open_input(format, NULL, demuxer, options);
}

static void describe_error(int error, char message[AV_ERROR_MAX_STRING_SIZE]) {
    message[0] = '\0';
    if (error < 0) av_strerror(error, message, AV_ERROR_MAX_STRING_SIZE);
    for (char *c = message; *c; c++) {
        if (*c < 32 || *c > 126 || *c == '"' || *c == '\\') *c = '?';
    }
}

#endif
