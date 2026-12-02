#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <climits>
#include <mutex>
#include <new>
#include <sstream>
#include <string>
#include <vector>
#include <sys/stat.h>
#include <unistd.h>

#ifdef TS2MP4_HAS_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
}
#endif

namespace {
std::atomic_bool cancelled{false};
std::mutex error_mutex;
std::string last_error;

void set_error(const std::string &value) {
    std::lock_guard<std::mutex> lock(error_mutex);
    last_error = value;
}

#ifdef TS2MP4_HAS_FFMPEG
std::string ff_error(int code) {
    char buffer[AV_ERROR_MAX_STRING_SIZE]{};
    av_strerror(code, buffer, sizeof(buffer));
    return std::string(buffer);
}

int interrupt_callback(void *) {
    return cancelled.load() ? 1 : 0;
}

struct FdIoState {
    int fd = -1;
};

int read_fd(void *opaque, uint8_t *buffer, int buffer_size) {
    auto *state = static_cast<FdIoState *>(opaque);
    ssize_t count;
    do {
        count = ::read(state->fd, buffer, static_cast<size_t>(buffer_size));
    } while (count < 0 && errno == EINTR);
    if (count == 0) return AVERROR_EOF;
    return count < 0 ? AVERROR(errno) : static_cast<int>(count);
}

int write_fd(void *opaque, const uint8_t *buffer, int buffer_size) {
    auto *state = static_cast<FdIoState *>(opaque);
    int written = 0;
    while (written < buffer_size) {
        ssize_t count;
        do {
            count = ::write(
                state->fd,
                buffer + written,
                static_cast<size_t>(buffer_size - written)
            );
        } while (count < 0 && errno == EINTR);
        if (count < 0) return AVERROR(errno);
        if (count == 0) return AVERROR(EIO);
        written += static_cast<int>(count);
    }
    return written;
}

int64_t seek_fd(void *opaque, int64_t offset, int whence) {
    auto *state = static_cast<FdIoState *>(opaque);
    if ((whence & AVSEEK_SIZE) == AVSEEK_SIZE) {
        struct stat details {};
        return fstat(state->fd, &details) == 0 ? details.st_size : AVERROR(errno);
    }
    const int origin = whence & ~AVSEEK_FORCE;
    if (origin != SEEK_SET && origin != SEEK_CUR && origin != SEEK_END) return AVERROR(EINVAL);
    const off_t position = lseek(state->fd, static_cast<off_t>(offset), origin);
    return position < 0 ? AVERROR(errno) : static_cast<int64_t>(position);
}

int create_fd_io(int source_fd, bool writable, AVIOContext **io, FdIoState **state) {
    const int local_fd = dup(source_fd);
    if (local_fd < 0) return AVERROR(errno);
    if (writable) {
        if (lseek(local_fd, 0, SEEK_SET) < 0 || ftruncate(local_fd, 0) < 0) {
            const int code = AVERROR(errno);
            close(local_fd);
            return code;
        }
    } else {
        // Pipes are intentionally non-seekable; regular SAF descriptors start at zero.
        if (lseek(local_fd, 0, SEEK_SET) < 0 && errno != ESPIPE) {
            const int code = AVERROR(errno);
            close(local_fd);
            return code;
        }
    }

    constexpr int io_buffer_size = 64 * 1024;
    uint8_t *io_buffer = static_cast<uint8_t *>(av_malloc(io_buffer_size));
    auto *io_state = new (std::nothrow) FdIoState{local_fd};
    if (!io_buffer || !io_state) {
        av_free(io_buffer);
        delete io_state;
        close(local_fd);
        return AVERROR(ENOMEM);
    }
    AVIOContext *context = avio_alloc_context(
        io_buffer,
        io_buffer_size,
        writable ? 1 : 0,
        io_state,
        writable ? nullptr : read_fd,
        writable ? write_fd : nullptr,
        seek_fd
    );
    if (!context) {
        av_free(io_buffer);
        delete io_state;
        close(local_fd);
        return AVERROR(ENOMEM);
    }
    const off_t position = lseek(local_fd, 0, SEEK_CUR);
    context->seekable = position < 0 ? 0 : AVIO_SEEKABLE_NORMAL;
    *io = context;
    *state = io_state;
    return 0;
}

void close_fd_io(AVIOContext **io, FdIoState **state, bool flush) {
    if (*io && flush) avio_flush(*io);
    avio_context_free(io);
    if (*state) {
        if ((*state)->fd >= 0) close((*state)->fd);
        delete *state;
        *state = nullptr;
    }
}

double stream_frame_rate(const AVStream *stream) {
    const AVRational rate = av_guess_frame_rate(nullptr, const_cast<AVStream *>(stream), nullptr);
    return rate.den == 0 ? 0.0 : av_q2d(rate);
}

int open_input_fd(
    int fd,
    AVFormatContext **context,
    AVIOContext **io,
    FdIoState **io_state,
    bool transport_stream,
    bool bounded_probe = false,
    bool relax_timestamps = true
) {
    *context = avformat_alloc_context();
    if (!*context) return AVERROR(ENOMEM);
    int result = create_fd_io(fd, false, io, io_state);
    if (result < 0) return result;
    (*context)->pb = *io;
    (*context)->flags |= AVFMT_FLAG_CUSTOM_IO;
    (*context)->interrupt_callback = {interrupt_callback, nullptr};
    AVDictionary *options = nullptr;
    if (transport_stream && relax_timestamps) {
        // Never discard a packet implicitly: damaged input must be surfaced during validation
        // and skipped only after an explicit user decision.
        av_dict_set(&options, "fflags", "+genpts", 0);
        // Segment cuts legitimately rewind several seconds; keeping the default
        // tolerance would let the demuxer flag those packets as corrupt and
        // fight the segment clock below, which normalizes them itself.
        av_dict_set(&options, "dts_delta_threshold", "3600", 0);
    }
    if (bounded_probe) {
        av_dict_set(&options, "probesize", "8388608", 0);
        av_dict_set(&options, "analyzeduration", "5000000", 0);
    }
    result = avformat_open_input(context, nullptr, nullptr, &options);
    av_dict_free(&options);
    if (result >= 0) result = avformat_find_stream_info(*context, nullptr);
    return result;
}

int64_t relative_packet_time_us(const AVFormatContext *context, const AVPacket *packet) {
    const AVStream *stream = context->streams[packet->stream_index];
    const int64_t timestamp = packet->dts != AV_NOPTS_VALUE ? packet->dts : packet->pts;
    if (timestamp == AV_NOPTS_VALUE) return INT64_MAX;
    const int64_t absolute_us = av_rescale_q(timestamp, stream->time_base, AV_TIME_BASE_Q);
    const int64_t start_us = context->start_time == AV_NOPTS_VALUE ? 0 : context->start_time;
    return std::max<int64_t>(0, absolute_us - start_us);
}

struct TimestampState {
    int64_t last_dts = AV_NOPTS_VALUE;
    int64_t offset = 0;
    int64_t last_duration = 0;
    int64_t last_raw_dts = AV_NOPTS_VALUE;
    int64_t segment = -1;
};

// Segments are concatenated at the byte level, so each segment restarts its own
// timestamp base. Every stream therefore has to collapse the jump once, and all
// streams must collapse it to the *same* output instant: aligning each stream to
// its own last DTS drifts audio against video by one segment end-to-start delta
// per boundary, which is exactly the accumulation that ruins long merges.
// The first stream that sees the discontinuity fixes the new segment origin and
// every other stream reuses it.
struct MergeClock {
    int64_t segment = -1;
    int64_t segment_start = AV_NOPTS_VALUE;
    int64_t max_written = AV_NOPTS_VALUE;
};

int64_t packet_timestamp(const AVPacket *packet) {
    return packet->dts != AV_NOPTS_VALUE ? packet->dts : packet->pts;
}

void normalize_copy_packet(
    AVPacket *packet,
    const AVFormatContext *input_context,
    const AVStream *input_stream,
    const AVStream *output_stream,
    TimestampState *state,
    MergeClock *clock
) {
    if (input_context->start_time != AV_NOPTS_VALUE) {
        const int64_t start = av_rescale_q(input_context->start_time, AV_TIME_BASE_Q, input_stream->time_base);
        if (packet->pts != AV_NOPTS_VALUE) packet->pts -= start;
        if (packet->dts != AV_NOPTS_VALUE) packet->dts -= start;
    }
    av_packet_rescale_ts(packet, input_stream->time_base, output_stream->time_base);
    if (state) {
        const int64_t timestamp = packet_timestamp(packet);
        const int64_t step = packet->duration > 0
            ? packet->duration
            : std::max<int64_t>(state->last_duration, 1);
        if (timestamp != AV_NOPTS_VALUE) {
            if (clock) {
                if (clock->segment < 0) {
                    clock->segment = 0;
                    clock->segment_start = 0;
                }
                // A real segment cut rewinds far more than any B-frame reorder.
                const int64_t cut_delta = av_rescale_q(500000, AV_TIME_BASE_Q, output_stream->time_base);
                const bool boundary = state->last_raw_dts != AV_NOPTS_VALUE
                    && timestamp < state->last_raw_dts - cut_delta;
                if (boundary && state->segment >= clock->segment) {
                    clock->segment += 1;
                    // One tick keeps the cut seamless instead of inserting a frame
                    // of silence per segment, which would show up as a longer total
                    // duration once a job merges dozens of segments.
                    clock->segment_start = clock->max_written == AV_NOPTS_VALUE
                        ? 0
                        : clock->max_written + 1;
                }
                if (state->segment != clock->segment) {
                    state->segment = clock->segment;
                    const int64_t origin = clock->segment_start == AV_NOPTS_VALUE ? 0 : clock->segment_start;
                    state->offset = origin - timestamp;
                }
            }
            int64_t adjusted_dts = timestamp + state->offset;
            // Absorb intra-segment jitter only; offsets are recomputed at every
            // boundary, so this never accumulates across segments.
            if (state->last_dts != AV_NOPTS_VALUE && adjusted_dts <= state->last_dts) {
                state->offset += state->last_dts + step - adjusted_dts;
                adjusted_dts = timestamp + state->offset;
            }
            if (packet->dts != AV_NOPTS_VALUE) {
                packet->dts = adjusted_dts;
                if (packet->pts != AV_NOPTS_VALUE) packet->pts += state->offset;
            } else {
                packet->pts = adjusted_dts;
            }
            state->last_dts = adjusted_dts;
            state->last_raw_dts = timestamp;
            if (packet->duration > 0) state->last_duration = packet->duration;
        }
    }
    packet->pos = -1;
}

struct AudioRoute {
    int input_index = -1;
    int output_index = -1;
    bool copy = true;
    AVCodecContext *decoder = nullptr;
    AVCodecContext *encoder = nullptr;
    SwrContext *resampler = nullptr;
    AVAudioFifo *fifo = nullptr;
    int64_t next_pts = AV_NOPTS_VALUE;
};

void free_audio_route(AudioRoute &route) {
    av_audio_fifo_free(route.fifo);
    route.fifo = nullptr;
    swr_free(&route.resampler);
    avcodec_free_context(&route.decoder);
    avcodec_free_context(&route.encoder);
}

int write_encoded_packets(AudioRoute &route, AVFormatContext *output, AVFrame *frame) {
    int result = avcodec_send_frame(route.encoder, frame);
    if (result < 0) return result;
    AVPacket *packet = av_packet_alloc();
    if (!packet) return AVERROR(ENOMEM);
    while ((result = avcodec_receive_packet(route.encoder, packet)) >= 0) {
        AVStream *destination = output->streams[route.output_index];
        av_packet_rescale_ts(packet, route.encoder->time_base, destination->time_base);
        packet->stream_index = route.output_index;
        packet->pos = -1;
        result = av_interleaved_write_frame(output, packet);
        av_packet_unref(packet);
        if (result < 0) break;
    }
    av_packet_free(&packet);
    return result == AVERROR(EAGAIN) || result == AVERROR_EOF ? 0 : result;
}

int encode_fifo(AudioRoute &route, AVFormatContext *output, bool drain_all) {
    const int frame_size = route.encoder->frame_size > 0 ? route.encoder->frame_size : 1024;
    int result = 0;
    while (av_audio_fifo_size(route.fifo) >= frame_size || (drain_all && av_audio_fifo_size(route.fifo) > 0)) {
        const int available = av_audio_fifo_size(route.fifo);
        const int samples_to_read = std::min(available, frame_size);
        AVFrame *frame = av_frame_alloc();
        if (!frame) return AVERROR(ENOMEM);
        frame->nb_samples = frame_size;
        frame->format = route.encoder->sample_fmt;
        frame->sample_rate = route.encoder->sample_rate;
        result = av_channel_layout_copy(&frame->ch_layout, &route.encoder->ch_layout);
        if (result >= 0) result = av_frame_get_buffer(frame, 0);
        if (result >= 0 && av_audio_fifo_read(route.fifo, reinterpret_cast<void **>(frame->extended_data), samples_to_read) < samples_to_read) {
            result = AVERROR(EIO);
        }
        if (result >= 0 && samples_to_read < frame_size) {
            av_samples_set_silence(
                frame->extended_data,
                samples_to_read,
                frame_size - samples_to_read,
                route.encoder->ch_layout.nb_channels,
                route.encoder->sample_fmt
            );
        }
        if (result >= 0) {
            if (route.next_pts == AV_NOPTS_VALUE) route.next_pts = 0;
            frame->pts = route.next_pts;
            route.next_pts += frame->nb_samples;
            result = write_encoded_packets(route, output, frame);
        }
        av_frame_free(&frame);
        if (result < 0) return result;
    }
    return result;
}

int convert_decoded_frame(
    AudioRoute &route,
    AVFormatContext *input,
    AVStream *source_stream,
    AVFormatContext *output,
    AVFrame *input_frame
) {
    const int output_capacity = static_cast<int>(av_rescale_rnd(
        swr_get_delay(route.resampler, route.decoder->sample_rate) + input_frame->nb_samples,
        route.encoder->sample_rate,
        route.decoder->sample_rate,
        AV_ROUND_UP
    ));
    AVFrame *converted = av_frame_alloc();
    if (!converted) return AVERROR(ENOMEM);
    converted->nb_samples = output_capacity;
    converted->format = route.encoder->sample_fmt;
    converted->sample_rate = route.encoder->sample_rate;
    int result = av_channel_layout_copy(&converted->ch_layout, &route.encoder->ch_layout);
    if (result >= 0) result = av_frame_get_buffer(converted, 0);
    if (result >= 0) {
        result = swr_convert(
            route.resampler,
            converted->extended_data,
            output_capacity,
            const_cast<const uint8_t **>(input_frame->extended_data),
            input_frame->nb_samples
        );
    }
    if (result >= 0) {
        converted->nb_samples = result;
        if (route.next_pts == AV_NOPTS_VALUE) {
            const int64_t timestamp = input_frame->best_effort_timestamp != AV_NOPTS_VALUE
                ? input_frame->best_effort_timestamp : input_frame->pts;
            int64_t relative_us = 0;
            if (timestamp != AV_NOPTS_VALUE) {
                relative_us = av_rescale_q(timestamp, source_stream->time_base, AV_TIME_BASE_Q);
                if (input->start_time != AV_NOPTS_VALUE) relative_us -= input->start_time;
            }
            route.next_pts = av_rescale_q(std::max<int64_t>(0, relative_us), AV_TIME_BASE_Q, route.encoder->time_base);
        }
        const int current_size = av_audio_fifo_size(route.fifo);
        if (av_audio_fifo_realloc(route.fifo, current_size + converted->nb_samples) < 0 ||
            av_audio_fifo_write(route.fifo, reinterpret_cast<void **>(converted->extended_data), converted->nb_samples) < converted->nb_samples) {
            result = AVERROR(ENOMEM);
        } else {
            result = encode_fifo(route, output, false);
        }
    }
    av_frame_free(&converted);
    return result;
}

int decode_audio_packet(
    AudioRoute &route,
    AVFormatContext *input,
    AVStream *source_stream,
    AVFormatContext *output,
    AVPacket *packet
) {
    int result = avcodec_send_packet(route.decoder, packet);
    if (result < 0 && result != AVERROR_EOF) return result;
    AVFrame *frame = av_frame_alloc();
    if (!frame) return AVERROR(ENOMEM);
    while ((result = avcodec_receive_frame(route.decoder, frame)) >= 0) {
        result = convert_decoded_frame(route, input, source_stream, output, frame);
        av_frame_unref(frame);
        if (result < 0) break;
    }
    av_frame_free(&frame);
    return result == AVERROR(EAGAIN) || result == AVERROR_EOF ? 0 : result;
}

int setup_transcoded_audio(
    AudioRoute &route,
    AVFormatContext *output,
    AVStream *source,
    AVStream *destination
) {
    const AVCodec *decoder_codec = avcodec_find_decoder(source->codecpar->codec_id);
    const AVCodec *encoder_codec = avcodec_find_encoder(AV_CODEC_ID_AAC);
    if (!decoder_codec || !encoder_codec) return AVERROR_DECODER_NOT_FOUND;

    route.decoder = avcodec_alloc_context3(decoder_codec);
    route.encoder = avcodec_alloc_context3(encoder_codec);
    if (!route.decoder || !route.encoder) return AVERROR(ENOMEM);
    int result = avcodec_parameters_to_context(route.decoder, source->codecpar);
    if (result >= 0) {
        route.decoder->pkt_timebase = source->time_base;
        result = avcodec_open2(route.decoder, decoder_codec, nullptr);
    }
    if (result < 0) return result;

    if (route.decoder->ch_layout.nb_channels > 0) {
        result = av_channel_layout_copy(&route.encoder->ch_layout, &route.decoder->ch_layout);
    } else {
        av_channel_layout_default(&route.encoder->ch_layout, 2);
    }
    if (result < 0) return result;
    route.encoder->sample_rate = route.decoder->sample_rate > 0 ? route.decoder->sample_rate : 48000;
    route.encoder->bit_rate = 192000;
    route.encoder->time_base = {1, route.encoder->sample_rate};
    const void *sample_formats = nullptr;
    result = avcodec_get_supported_config(
        route.encoder, encoder_codec, AV_CODEC_CONFIG_SAMPLE_FORMAT, 0, &sample_formats, nullptr
    );
    if (result < 0) return result;
    route.encoder->sample_fmt = sample_formats
        ? *static_cast<const AVSampleFormat *>(sample_formats)
        : route.decoder->sample_fmt;
    if (output->oformat->flags & AVFMT_GLOBALHEADER) route.encoder->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    result = avcodec_open2(route.encoder, encoder_codec, nullptr);
    if (result >= 0) result = avcodec_parameters_from_context(destination->codecpar, route.encoder);
    if (result < 0) return result;
    destination->time_base = route.encoder->time_base;

    result = swr_alloc_set_opts2(
        &route.resampler,
        &route.encoder->ch_layout,
        route.encoder->sample_fmt,
        route.encoder->sample_rate,
        &route.decoder->ch_layout,
        route.decoder->sample_fmt,
        route.decoder->sample_rate,
        0,
        nullptr
    );
    if (result >= 0) result = swr_init(route.resampler);
    if (result < 0) return result;
    route.fifo = av_audio_fifo_alloc(
        route.encoder->sample_fmt,
        route.encoder->ch_layout.nb_channels,
        std::max(route.encoder->frame_size, 1)
    );
    return route.fifo ? 0 : AVERROR(ENOMEM);
}
#endif
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeIsAvailable(JNIEnv *, jobject) {
#ifdef TS2MP4_HAS_FFMPEG
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeBuildInfo(JNIEnv *env, jobject) {
#ifndef TS2MP4_HAS_FFMPEG
    return env->NewStringUTF("FFmpeg unavailable");
#else
    const std::string info = std::string("FFmpeg ") + av_version_info() +
        "; native stream copy/AAC; network disabled";
    return env->NewStringUTF(info.c_str());
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeProbe(JNIEnv *env, jobject, jint fd) {
#ifndef TS2MP4_HAS_FFMPEG
    set_error("Native FFmpeg core was not bundled in this build");
    return nullptr;
#else
    cancelled.store(false);
    AVFormatContext *context = nullptr;
    AVIOContext *input_io = nullptr;
    FdIoState *input_state = nullptr;
    int result = open_input_fd(fd, &context, &input_io, &input_state, false, true);
    if (result < 0) {
        set_error("Probe failed: " + ff_error(result));
        if (context) avformat_close_input(&context);
        close_fd_io(&input_io, &input_state, false);
        return nullptr;
    }

    std::ostringstream video;
    std::ostringstream audio;
    bool first_audio = true;
    for (unsigned int index = 0; index < context->nb_streams; ++index) {
        const AVStream *stream = context->streams[index];
        const AVCodecParameters *parameters = stream->codecpar;
        const char *codec_name = avcodec_get_name(parameters->codec_id);
        if (parameters->codec_type == AVMEDIA_TYPE_VIDEO && video.tellp() == std::streampos(0)) {
            video << codec_name << ',' << parameters->width << ',' << parameters->height << ','
                  << stream_frame_rate(stream);
        } else if (parameters->codec_type == AVMEDIA_TYPE_AUDIO) {
            if (!first_audio) audio << '|';
            first_audio = false;
            audio << codec_name << ',' << parameters->ch_layout.nb_channels << ',' << parameters->sample_rate;
        }
    }
    const int64_t duration_us = context->duration == AV_NOPTS_VALUE ? 0 : context->duration;
    const std::string descriptor = "video=" + video.str() + ";audio=" + audio.str() +
                                   ";durationUs=" + std::to_string(duration_us);
    avformat_close_input(&context);
    close_fd_io(&input_io, &input_state, false);
    return env->NewStringUTF(descriptor.c_str());
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeRemux(JNIEnv *, jobject, jint input_fd, jint output_fd) {
#ifndef TS2MP4_HAS_FFMPEG
    set_error("Native FFmpeg core was not bundled in this build");
    return -1;
#else
    cancelled.store(false);
    set_error("");
    AVFormatContext *input = nullptr;
    AVFormatContext *output = nullptr;
    AVIOContext *input_io = nullptr;
    AVIOContext *output_io = nullptr;
    FdIoState *input_state = nullptr;
    FdIoState *output_state = nullptr;
    std::string failure_stage = "opening the input stream";
    int result = open_input_fd(input_fd, &input, &input_io, &input_state, true);
    if (result >= 0) {
        failure_stage = "creating the MP4 container";
        result = avformat_alloc_output_context2(&output, nullptr, "mp4", nullptr);
    }

    std::vector<int> stream_map;
    if (result >= 0) {
        stream_map.assign(input->nb_streams, -1);
        bool video_added = false;
        for (unsigned int index = 0; index < input->nb_streams; ++index) {
            AVStream *source = input->streams[index];
            const AVMediaType type = source->codecpar->codec_type;
            if (type != AVMEDIA_TYPE_AUDIO && (type != AVMEDIA_TYPE_VIDEO || video_added)) continue;
            AVStream *destination = avformat_new_stream(output, nullptr);
            if (!destination) {
                result = AVERROR(ENOMEM);
                break;
            }
            result = avcodec_parameters_copy(destination->codecpar, source->codecpar);
            if (result < 0) break;
            destination->codecpar->codec_tag = 0;
            destination->time_base = source->time_base;
            stream_map[index] = destination->index;
            if (type == AVMEDIA_TYPE_VIDEO) video_added = true;
        }
    }

    if (result >= 0 && !(output->oformat->flags & AVFMT_NOFILE)) {
        failure_stage = "attaching the authorized output file";
        result = create_fd_io(output_fd, true, &output_io, &output_state);
        if (result >= 0) {
            output->pb = output_io;
            output->flags |= AVFMT_FLAG_CUSTOM_IO;
        }
    }
    if (result >= 0) {
        failure_stage = "writing the MP4 header";
        output->avoid_negative_ts = AVFMT_AVOID_NEG_TS_MAKE_ZERO;
        result = avformat_write_header(output, nullptr);
    }

    AVPacket *packet = nullptr;
    if (result >= 0) {
        failure_stage = "allocating a media packet";
        packet = av_packet_alloc();
        if (!packet) result = AVERROR(ENOMEM);
    }
    int read_result = 0;
    std::vector<TimestampState> timestamp_states(output ? output->nb_streams : 0);
    MergeClock clock;
    if (result >= 0) failure_stage = "writing media packets";
    while (result >= 0 && !cancelled.load() && (read_result = av_read_frame(input, packet)) >= 0) {
        if (packet->stream_index < 0 || static_cast<size_t>(packet->stream_index) >= stream_map.size() ||
            stream_map[packet->stream_index] < 0) {
            av_packet_unref(packet);
            continue;
        }
        AVStream *source = input->streams[packet->stream_index];
        packet->stream_index = stream_map[packet->stream_index];
        AVStream *destination = output->streams[packet->stream_index];
        normalize_copy_packet(
            packet,
            input,
            source,
            destination,
            &timestamp_states[packet->stream_index],
            &clock
        );
        const int64_t packet_end = packet_timestamp(packet) == AV_NOPTS_VALUE
            ? AV_NOPTS_VALUE
            : packet_timestamp(packet) + std::max<int64_t>(packet->duration, 1);
        result = av_interleaved_write_frame(output, packet);
        if (result >= 0 && packet_end != AV_NOPTS_VALUE &&
            (clock.max_written == AV_NOPTS_VALUE || packet_end > clock.max_written)) {
            clock.max_written = packet_end;
        }
        av_packet_unref(packet);
    }
    if (result >= 0 && !cancelled.load() && read_result < 0 && read_result != AVERROR_EOF) {
        failure_stage = "reading media packets";
        result = read_result;
    }
    if (result >= 0 && cancelled.load()) result = AVERROR_EXIT;
    if (result >= 0) {
        failure_stage = "finalizing the MP4 file";
        result = av_write_trailer(output);
    }
    av_packet_free(&packet);

    if (result < 0) set_error("Remux failed while " + failure_stage + ": " + ff_error(result));
    if (input) avformat_close_input(&input);
    if (output) {
        output->pb = nullptr;
        avformat_free_context(output);
    }
    close_fd_io(&input_io, &input_state, false);
    close_fd_io(&output_io, &output_state, true);
    return result;
#endif
}

/// Maps one segment's input streams onto the output streams created from the
/// first segment. Extra video tracks in later segments are dropped, audio is
/// matched in order, which is what the concat demuxer does.
int build_segment_stream_map(
    AVFormatContext *input,
    AVFormatContext *output,
    bool first_segment,
    std::vector<int> *mapping
) {
    mapping->assign(input->nb_streams, -1);
    int cursor = 0;
    bool video_added = false;
    for (unsigned int index = 0; index < input->nb_streams; ++index) {
        AVStream *source = input->streams[index];
        const AVMediaType type = source->codecpar->codec_type;
        if (type != AVMEDIA_TYPE_AUDIO && (type != AVMEDIA_TYPE_VIDEO || video_added)) continue;
        if (type == AVMEDIA_TYPE_VIDEO) video_added = true;
        if (first_segment) {
            AVStream *destination = avformat_new_stream(output, nullptr);
            if (!destination) return AVERROR(ENOMEM);
            const int result = avcodec_parameters_copy(destination->codecpar, source->codecpar);
            if (result < 0) return result;
            destination->codecpar->codec_tag = 0;
            destination->time_base = source->time_base;
            if (destination->time_base.num <= 0 || destination->time_base.den <= 0) {
                destination->time_base = AVRational{1, 90000};
            }
            (*mapping)[index] = destination->index;
        } else {
            while (cursor < static_cast<int>(output->nb_streams) &&
                   output->streams[cursor]->codecpar->codec_type != type) {
                ++cursor;
            }
            if (cursor < static_cast<int>(output->nb_streams)) {
                (*mapping)[index] = cursor;
                ++cursor;
            }
        }
    }
    return 0;
}

/// Rewrites a packet onto the merged timeline. The first timestamp seen in a
/// segment fixes `*segment_start_us`, so the source PTS/PCR of that segment is
/// irrelevant: the output clock is the sum of the real segment durations, and
/// audio/video keep their relative offset because they share one reference.
void stamp_segment_packet(
    AVPacket *packet,
    const AVStream *input_stream,
    AVStream *output_stream,
    int64_t base_us,
    int64_t *segment_start_us,
    int64_t *last_dts
) {
    const int64_t timestamp = packet->dts != AV_NOPTS_VALUE ? packet->dts : packet->pts;
    const int64_t offset_us = (packet->pts != AV_NOPTS_VALUE && packet->dts != AV_NOPTS_VALUE)
        ? packet->pts - packet->dts
        : 0;
    const int64_t offset = av_rescale_q(offset_us, input_stream->time_base, output_stream->time_base);
    int64_t target = AV_NOPTS_VALUE;
    if (timestamp == AV_NOPTS_VALUE) {
        target = last_dts && *last_dts != AV_NOPTS_VALUE
            ? *last_dts + 1
            : av_rescale_q(base_us, AV_TIME_BASE_Q, output_stream->time_base);
    } else {
        const int64_t absolute_us = av_rescale_q(timestamp, input_stream->time_base, AV_TIME_BASE_Q);
        // A segment without a usable start_time still gets a stable reference:
        // its own first packet. Using an absolute source timestamp here would
        // push the output clock hours forward on the very first segment.
        if (*segment_start_us == AV_NOPTS_VALUE) *segment_start_us = absolute_us;
        const int64_t relative_us = std::max<int64_t>(0, absolute_us - *segment_start_us);
        target = av_rescale_q(base_us + relative_us, AV_TIME_BASE_Q, output_stream->time_base);
        // Packets that collide with the previous segment (duration estimate was
        // short) are nudged forward instead of being written backwards.
        if (last_dts && *last_dts != AV_NOPTS_VALUE && target <= *last_dts) target = *last_dts + 1;
    }
    packet->dts = target;
    packet->pts = target + offset;
    packet->duration = av_rescale_q(
        std::max<int64_t>(packet->duration, 0),
        input_stream->time_base,
        output_stream->time_base
    );
    if (last_dts) *last_dts = target;
    packet->pos = -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeRemuxSegments(
    JNIEnv *env, jobject, jobject provider, jint output_fd
) {
#ifndef TS2MP4_HAS_FFMPEG
    set_error("Native FFmpeg core was not bundled in this build");
    return -1;
#else
    if (!provider) {
        set_error("No segment provider was supplied");
        return AVERROR(EINVAL);
    }
    jclass provider_class = env->GetObjectClass(provider);
    jmethodID segment_count = env->GetMethodID(provider_class, "segmentCount", "()I");
    jmethodID open_segment = env->GetMethodID(provider_class, "openSegment", "(I)I");
    jmethodID close_segment = env->GetMethodID(provider_class, "closeSegment", "(II)V");
    if (!segment_count || !open_segment || !close_segment) {
        env->ExceptionClear();
        set_error("Segment provider is missing the required callbacks");
        return AVERROR(EINVAL);
    }
    const jint count = env->CallIntMethod(provider, segment_count);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        set_error("Unable to query the segment count");
        return AVERROR(EINVAL);
    }
    if (count <= 0) {
        set_error("No input segments were supplied");
        return AVERROR(EINVAL);
    }

    cancelled.store(false);
    set_error("");

    AVFormatContext *output = nullptr;
    AVIOContext *output_io = nullptr;
    FdIoState *output_state = nullptr;
    AVPacket *packet = nullptr;
    std::vector<int> mapping;
    std::vector<int64_t> last_dts;
    std::string failure_stage = "creating the MP4 container";
    int64_t base_us = 0;
    bool header_written = false;

    int result = avformat_alloc_output_context2(&output, nullptr, "mp4", nullptr);
    if (result >= 0 && !(output->oformat->flags & AVFMT_NOFILE)) {
        failure_stage = "attaching the authorized output file";
        result = create_fd_io(output_fd, true, &output_io, &output_state);
        if (result >= 0) {
            output->pb = output_io;
            output->flags |= AVFMT_FLAG_CUSTOM_IO;
        }
    }
    if (result >= 0) {
        packet = av_packet_alloc();
        if (!packet) result = AVERROR(ENOMEM);
    }

    for (jint index = 0; result >= 0 && index < count && !cancelled.load(); ++index) {
        const std::string label = "segment " + std::to_string(index + 1) + "/" + std::to_string(count);
        failure_stage = "opening " + label;
        const jint fd = env->CallIntMethod(provider, open_segment, index);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            set_error("Unable to open " + label);
            result = AVERROR(EIO);
            break;
        }
        if (fd < 0) {
            set_error("Unable to open " + label);
            result = AVERROR(EIO);
            break;
        }

        AVFormatContext *input = nullptr;
        AVIOContext *input_io = nullptr;
        FdIoState *input_state = nullptr;
        // Strict defaults per segment: with a fresh demuxer there is no boundary to
        // absorb, so FFmpeg's own continuity handling is exactly what we want.
        result = open_input_fd(fd, &input, &input_io, &input_state, true, true, false);


        if (result >= 0) {
            failure_stage = "mapping streams for " + label;
            result = build_segment_stream_map(input, output, !header_written, &mapping);
        }
        if (result >= 0 && !header_written) {
            failure_stage = "writing the MP4 header";
            output->avoid_negative_ts = AVFMT_AVOID_NEG_TS_MAKE_ZERO;
            result = avformat_write_header(output, nullptr);
            if (result >= 0) {
                header_written = true;
                last_dts.assign(output->nb_streams, AV_NOPTS_VALUE);
            }
        }

        int64_t measured_end_us = 0;
        int64_t segment_start_us = input && input->start_time != AV_NOPTS_VALUE
            ? input->start_time
            : AV_NOPTS_VALUE;
        int read_result = 0;
        if (result >= 0) failure_stage = "writing " + label;
        while (result >= 0 && !cancelled.load() && (read_result = av_read_frame(input, packet)) >= 0) {
            if (packet->stream_index < 0 || static_cast<size_t>(packet->stream_index) >= mapping.size() ||
                mapping[packet->stream_index] < 0) {
                av_packet_unref(packet);
                continue;
            }
            const int output_index = mapping[packet->stream_index];
            AVStream *source = input->streams[packet->stream_index];
            AVStream *destination = output->streams[output_index];
            stamp_segment_packet(
                packet,
                source,
                destination,
                base_us,
                &segment_start_us,
                &last_dts[output_index]
            );
            // Measured on the merged timeline, after any anti-collision nudge, so
            // the next segment starts exactly where this one really ended.
            const int64_t packet_end_us = av_rescale_q(
                packet->dts + std::max<int64_t>(packet->duration, 0),
                destination->time_base,
                AV_TIME_BASE_Q
            );
            measured_end_us = std::max(measured_end_us, packet_end_us);
            packet->stream_index = output_index;
            result = av_interleaved_write_frame(output, packet);
            av_packet_unref(packet);
        }
        if (result >= 0 && !cancelled.load() && read_result < 0 && read_result != AVERROR_EOF) {
            failure_stage = "reading " + label;
            result = read_result;
        }

        // The concatenated timeline advances by the real duration of the segment.
        if (result >= 0) {
            const int64_t duration_us = input && input->duration != AV_NOPTS_VALUE ? input->duration : 0;
            base_us = measured_end_us > 0 ? measured_end_us : base_us + std::max<int64_t>(duration_us, 0);
        }

        if (input) avformat_close_input(&input);
        close_fd_io(&input_io, &input_state, false);
        env->CallVoidMethod(provider, close_segment, index, fd);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    if (result >= 0 && cancelled.load()) result = AVERROR_EXIT;
    if (result >= 0 && !header_written) {
        set_error("No readable segments were supplied");
        result = AVERROR_INVALIDDATA;
    }
    if (result >= 0) {
        failure_stage = "finalizing the MP4 file";
        result = av_write_trailer(output);
    }
    av_packet_free(&packet);

    if (result < 0) set_error("Remux failed while " + failure_stage + ": " + ff_error(result));
    if (output) {
        output->pb = nullptr;
        avformat_free_context(output);
    }
    close_fd_io(&output_io, &output_state, true);
    return result;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeMuxTranscodedVideo(
    JNIEnv *, jobject, jint video_fd, jint source_fd, jint output_fd
) {
#ifndef TS2MP4_HAS_FFMPEG
    set_error("Native FFmpeg core was not bundled in this build");
    return -1;
#else
    cancelled.store(false);
    set_error("");
    AVFormatContext *video_input = nullptr;
    AVFormatContext *source_input = nullptr;
    AVFormatContext *output = nullptr;
    AVPacket *video_packet = nullptr;
    AVPacket *audio_packet = nullptr;
    std::vector<AudioRoute> audio_routes;
    std::vector<int> audio_route_by_stream;
    std::vector<TimestampState> timestamp_states;
    AVIOContext *video_io = nullptr;
    AVIOContext *source_io = nullptr;
    AVIOContext *output_io = nullptr;
    FdIoState *video_state = nullptr;
    FdIoState *source_state = nullptr;
    FdIoState *output_state = nullptr;
    int result = open_input_fd(video_fd, &video_input, &video_io, &video_state, false);
    if (result >= 0) {
        result = open_input_fd(source_fd, &source_input, &source_io, &source_state, true);
    }

    int video_stream_index = -1;
    if (result >= 0) {
        video_stream_index = av_find_best_stream(video_input, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
        if (video_stream_index < 0) result = video_stream_index;
    }
    if (result >= 0) {
        result = avformat_alloc_output_context2(&output, nullptr, "mp4", nullptr);
    }

    int output_video_index = -1;
    if (result >= 0) {
        AVStream *source_video = video_input->streams[video_stream_index];
        AVStream *destination_video = avformat_new_stream(output, nullptr);
        if (!destination_video) {
            result = AVERROR(ENOMEM);
        } else {
            result = avcodec_parameters_copy(destination_video->codecpar, source_video->codecpar);
            destination_video->codecpar->codec_tag = 0;
            destination_video->time_base = source_video->time_base;
            output_video_index = destination_video->index;
        }
    }

    if (result >= 0) {
        audio_route_by_stream.assign(source_input->nb_streams, -1);
        for (unsigned int index = 0; index < source_input->nb_streams; ++index) {
            AVStream *source = source_input->streams[index];
            if (source->codecpar->codec_type != AVMEDIA_TYPE_AUDIO) continue;
            AVStream *destination = avformat_new_stream(output, nullptr);
            if (!destination) {
                result = AVERROR(ENOMEM);
                break;
            }
            AudioRoute route;
            route.input_index = static_cast<int>(index);
            route.output_index = destination->index;
            route.copy = source->codecpar->codec_id == AV_CODEC_ID_AAC;
            if (route.copy) {
                result = avcodec_parameters_copy(destination->codecpar, source->codecpar);
                destination->codecpar->codec_tag = 0;
                destination->time_base = source->time_base;
            } else {
                result = setup_transcoded_audio(route, output, source, destination);
            }
            if (result < 0) {
                free_audio_route(route);
                break;
            }
            audio_route_by_stream[index] = static_cast<int>(audio_routes.size());
            audio_routes.push_back(route);
        }
    }

    if (result >= 0 && !(output->oformat->flags & AVFMT_NOFILE)) {
        result = create_fd_io(output_fd, true, &output_io, &output_state);
        if (result >= 0) {
            output->pb = output_io;
            output->flags |= AVFMT_FLAG_CUSTOM_IO;
        }
    }
    if (result >= 0) {
        output->avoid_negative_ts = AVFMT_AVOID_NEG_TS_MAKE_ZERO;
        output->max_interleave_delta = 2 * AV_TIME_BASE;
        result = avformat_write_header(output, nullptr);
        if (result >= 0) timestamp_states.resize(output->nb_streams);
    }

    video_packet = av_packet_alloc();
    audio_packet = av_packet_alloc();
    if (result >= 0 && (!video_packet || !audio_packet)) result = AVERROR(ENOMEM);

    auto read_video = [&]() -> int {
        av_packet_unref(video_packet);
        int code;
        while ((code = av_read_frame(video_input, video_packet)) >= 0) {
            if (video_packet->stream_index == video_stream_index) return 0;
            av_packet_unref(video_packet);
        }
        return code;
    };
    auto read_audio = [&]() -> int {
        av_packet_unref(audio_packet);
        int code;
        while ((code = av_read_frame(source_input, audio_packet)) >= 0) {
            if (audio_packet->stream_index >= 0 &&
                static_cast<size_t>(audio_packet->stream_index) < audio_route_by_stream.size() &&
                audio_route_by_stream[audio_packet->stream_index] >= 0) {
                return 0;
            }
            av_packet_unref(audio_packet);
        }
        return code;
    };

    bool have_video = result >= 0 && read_video() >= 0;
    bool have_audio = result >= 0 && read_audio() >= 0;
    while (result >= 0 && !cancelled.load() && (have_video || have_audio)) {
        const bool choose_video = have_video && (!have_audio ||
            relative_packet_time_us(video_input, video_packet) <= relative_packet_time_us(source_input, audio_packet));
        if (choose_video) {
            AVStream *source = video_input->streams[video_stream_index];
            AVStream *destination = output->streams[output_video_index];
            normalize_copy_packet(
                video_packet,
                video_input,
                source,
                destination,
                &timestamp_states[output_video_index],
                nullptr
            );
            video_packet->stream_index = output_video_index;
            result = av_interleaved_write_frame(output, video_packet);
            have_video = result >= 0 && read_video() >= 0;
        } else {
            const int source_index = audio_packet->stream_index;
            AudioRoute &route = audio_routes[audio_route_by_stream[source_index]];
            AVStream *source = source_input->streams[source_index];
            if (route.copy) {
                AVStream *destination = output->streams[route.output_index];
                normalize_copy_packet(
                    audio_packet,
                    source_input,
                    source,
                    destination,
                    &timestamp_states[route.output_index],
                    nullptr
                );
                audio_packet->stream_index = route.output_index;
                result = av_interleaved_write_frame(output, audio_packet);
            } else {
                result = decode_audio_packet(route, source_input, source, output, audio_packet);
            }
            have_audio = result >= 0 && read_audio() >= 0;
        }
    }

    if (result >= 0 && cancelled.load()) result = AVERROR_EXIT;
    if (result >= 0) {
        for (AudioRoute &route : audio_routes) {
            if (route.copy) continue;
            AVStream *source = source_input->streams[route.input_index];
            result = decode_audio_packet(route, source_input, source, output, nullptr);
            if (result >= 0) result = encode_fifo(route, output, true);
            if (result >= 0) result = write_encoded_packets(route, output, nullptr);
            if (result < 0) break;
        }
    }
    if (result >= 0) result = av_write_trailer(output);

    if (result < 0) set_error("Compatibility mux failed: " + ff_error(result));
    av_packet_free(&video_packet);
    av_packet_free(&audio_packet);
    for (AudioRoute &route : audio_routes) free_audio_route(route);
    if (video_input) avformat_close_input(&video_input);
    if (source_input) avformat_close_input(&source_input);
    if (output) {
        output->pb = nullptr;
        avformat_free_context(output);
    }
    close_fd_io(&video_io, &video_state, false);
    close_fd_io(&source_io, &source_state, false);
    close_fd_io(&output_io, &output_state, true);
    return result;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeCancel(JNIEnv *, jobject) {
    cancelled.store(true);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_ts2mp4_mediacore_NativeMediaCore_nativeLastError(JNIEnv *env, jobject) {
    std::lock_guard<std::mutex> lock(error_mutex);
    return env->NewStringUTF(last_error.c_str());
}
