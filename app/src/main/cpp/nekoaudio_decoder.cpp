#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

#define DR_FLAC_IMPLEMENTATION
#define DR_FLAC_NO_OGG
#define DR_MP3_IMPLEMENTATION
#define DR_MP3_ONLY_MP3
#define DR_WAV_IMPLEMENTATION
#include "third_party/dr_flac.h"
#include "third_party/dr_mp3.h"
#include "third_party/dr_wav.h"

namespace {

struct WavWriter {
    FILE* f = nullptr;
    uint32_t sampleRate = 0;
    uint16_t channels = 0;
    uint64_t frames = 0;
    bool open(const char* path, uint32_t sr, uint16_t ch) {
        f = std::fopen(path, "wb");
        if (!f) return false;
        sampleRate = sr;
        channels = ch;
        unsigned char hdr[44] = {0};
        std::memcpy(hdr, "RIFF", 4);
        std::memcpy(hdr + 8, "WAVEfmt ", 8);
        uint32_t fmtSize = 16, tag = 3, byteRate = sr * ch * 4;
        uint16_t blockAlign = (uint16_t)(ch * 4), bits = 32;
        std::memcpy(hdr + 16, &fmtSize, 4);
        std::memcpy(hdr + 20, &tag, 4);
        std::memcpy(hdr + 22, &ch, 2);
        std::memcpy(hdr + 24, &sr, 4);
        std::memcpy(hdr + 28, &byteRate, 4);
        std::memcpy(hdr + 32, &blockAlign, 2);
        std::memcpy(hdr + 34, &bits, 2);
        std::memcpy(hdr + 36, "data", 4);
        return std::fwrite(hdr, 1, 44, f) == 44;
    }
    bool write(const float* pcm, size_t count) {
        if (!f || count == 0) return true;
        if (std::fwrite(pcm, sizeof(float), count, f) != count) return false;
        frames += count / channels;
        return true;
    }
    void close() {
        if (!f) return;
        uint64_t dataBytes = frames * channels * 4ULL;
        uint32_t riff = (uint32_t)(dataBytes + 36ULL);
        uint32_t data = (uint32_t)dataBytes;
        std::fseek(f, 4, SEEK_SET); std::fwrite(&riff, 4, 1, f);
        std::fseek(f, 40, SEEK_SET); std::fwrite(&data, 4, 1, f);
        std::fclose(f); f = nullptr;
    }
};

static std::string decodeFlac(const char* inPath, const char* outPath) {
    drflac* dec = drflac_open_file(inPath, nullptr);
    if (!dec) return "ERR:drflac_open_file";
    WavWriter w;
    if (!w.open(outPath, dec->sampleRate, (uint16_t)dec->channels)) { drflac_close(dec); return "ERR:open_output"; }
    float buf[4096 * 2];
    drflac_uint64 total = 0;
    while (true) {
        drflac_uint64 n = drflac_read_pcm_frames_f32(dec, 4096, buf);
        if (n == 0) break;
        if (!w.write(buf, (size_t)n * dec->channels)) { w.close(); drflac_close(dec); return "ERR:write"; }
        total += n;
    }
    uint32_t sr = dec->sampleRate; uint16_t ch = (uint16_t)dec->channels;
    drflac_close(dec); w.close();
    char r[128]; std::snprintf(r, sizeof(r), "OK:flac:sr=%u:ch=%u:frames=%llu", sr, ch, (unsigned long long)total);
    return r;
}

static std::string decodeMp3(const char* inPath, const char* outPath) {
    drmp3 dec;
    if (!drmp3_init_file(&dec, inPath, nullptr)) return "ERR:drmp3_init_file";
    WavWriter w;
    if (!w.open(outPath, dec.sampleRate, (uint16_t)dec.channels)) { drmp3_uninit(&dec); return "ERR:open_output"; }
    float buf[4096 * 2];
    drmp3_uint64 total = 0;
    while (true) {
        drmp3_uint64 n = drmp3_read_pcm_frames_f32(&dec, 4096, buf);
        if (n == 0) break;
        if (!w.write(buf, (size_t)n * dec.channels)) { w.close(); drmp3_uninit(&dec); return "ERR:write"; }
        total += n;
    }
    uint32_t sr = dec.sampleRate; uint16_t ch = (uint16_t)dec.channels;
    drmp3_uninit(&dec); w.close();
    char r[128]; std::snprintf(r, sizeof(r), "OK:mp3:sr=%u:ch=%u:frames=%llu", sr, ch, (unsigned long long)total);
    return r;
}

static std::string decodeWav(const char* inPath, const char* outPath) {
    drwav dec;
    if (!drwav_init_file(&dec, inPath, nullptr)) return "ERR:drwav_init_file";
    WavWriter w;
    if (!w.open(outPath, dec.sampleRate, (uint16_t)dec.channels)) { drwav_uninit(&dec); return "ERR:open_output"; }
    float buf[4096 * 2];
    drwav_uint64 total = 0;
    while (true) {
        drwav_uint64 n = drwav_read_pcm_frames_f32(&dec, 4096, buf);
        if (n == 0) break;
        if (!w.write(buf, (size_t)n * dec.channels)) { w.close(); drwav_uninit(&dec); return "ERR:write"; }
        total += n;
    }
    uint32_t sr = dec.sampleRate; uint16_t ch = (uint16_t)dec.channels;
    drwav_uninit(&dec); w.close();
    char r[128]; std::snprintf(r, sizeof(r), "OK:wav:sr=%u:ch=%u:frames=%llu", sr, ch, (unsigned long long)total);
    return r;
}

} // namespace

extern "C" int nekoaudio_decode_to_wav(const char* in, const char* out, char* result, int result_size) {
    if (!in || !out || !result || result_size <= 1) return -1;
    std::string lower = in;
    for (char& c : lower) if (c >= 'A' && c <= 'Z') c = (char)(c - 'A' + 'a');
    std::string r;
    if (lower.size() >= 5 && lower.compare(lower.size() - 5, 5, ".flac") == 0) r = decodeFlac(in, out);
    else if (lower.size() >= 4 && lower.compare(lower.size() - 4, 4, ".mp3") == 0) r = decodeMp3(in, out);
    else if (lower.size() >= 4 && lower.compare(lower.size() - 4, 4, ".wav") == 0) r = decodeWav(in, out);
    else r = "ERR:unsupported_extension";
    std::snprintf(result, (size_t)result_size, "%s", r.c_str());
    return r.rfind("OK:", 0) == 0 ? 0 : -1;
}
