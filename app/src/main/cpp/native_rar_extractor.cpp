#include <jni.h>
#include <archive.h>
#include <archive_entry.h>
#include <unistd.h>
#include <cerrno>
#include <cctype>
#include <cstdint>
#include <limits>
#include <new>
#include <string>
#include <vector>

namespace {
constexpr size_t kIoBufferBytes = 1024U * 1024U;
struct FdReader {
    int fd;
    std::vector<unsigned char> buffer;
};

int readerOpen(struct archive*, void*) {
    return ARCHIVE_OK;
}

la_ssize_t readerRead(struct archive*, void* clientData, const void** output) {
    auto* reader = static_cast<FdReader*>(clientData);
    for (;;) {
        const ssize_t count = ::read(reader->fd, reader->buffer.data(), reader->buffer.size());
        if (count < 0 && errno == EINTR) continue;
        if (count < 0) return -1;
        *output = reader->buffer.data();
        return static_cast<la_ssize_t>(count);
    }
}

int readerClose(struct archive*, void*) {
    return ARCHIVE_OK;
}

bool safeEntryName(const char* rawName) {
    if (rawName == nullptr || rawName[0] == '\0') return false;
    std::string name(rawName);
    if (name.find('\0') != std::string::npos) return false;
    for (char& ch : name) if (ch == '\\') ch = '/';
    if (name.front() == '/' || (name.size() > 1U && std::isalpha(
            static_cast<unsigned char>(name[0])) && name[1] == ':')) return false;
    size_t start = 0;
    while (start <= name.size()) {
        const size_t end = name.find('/', start);
        const std::string component = name.substr(
            start, end == std::string::npos ? std::string::npos : end - start);
        if (component == "..") return false;
        if (end == std::string::npos) break;
        start = end + 1U;
    }
    return true;
}

bool isDatabaseName(const char* rawName) {
    if (rawName == nullptr) return false;
    const std::string name(rawName);
    const size_t slash = name.find_last_of("/\\");
    const std::string base = slash == std::string::npos ? name : name.substr(slash + 1U);
    const size_t dot = base.find_last_of('.');
    if (dot == std::string::npos) return false;
    std::string extension = base.substr(dot + 1U);
    for (char& ch : extension) ch = static_cast<char>(
        std::tolower(static_cast<unsigned char>(ch)));
    return extension == "db" || extension == "sqlite" || extension == "sqlite3";
}

bool writeFully(int fd, const unsigned char* data, size_t length) {
    size_t offset = 0;
    while (offset < length) {
        const ssize_t written = ::write(fd, data + offset, length - offset);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return false;
        offset += static_cast<size_t>(written);
    }
    return true;
}

void notifyProgress(JNIEnv* env, jobject listener, jmethodID method, jlong bytes) {
    if (listener == nullptr || method == nullptr) return;
    env->CallVoidMethod(listener, method, bytes);
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeRarFormatCapabilities(
    JNIEnv*, jobject) {
    struct archive* reader = archive_read_new();
    if (reader == nullptr) return 0;
    jint capabilities = 0;
    if (archive_read_support_format_rar(reader) >= ARCHIVE_WARN) capabilities |= 1;
    if (archive_read_support_format_rar5(reader) >= ARCHIVE_WARN) capabilities |= 2;
    archive_read_free(reader);
    return capabilities;
}


extern "C" JNIEXPORT jint JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeArchiveSizeWidthBits(
    JNIEnv*, jobject) {
    return static_cast<jint>(sizeof(la_int64_t) * 8U);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeExtractSqlite(
    JNIEnv* env, jobject, jint inputFd, jint outputFd, jobject progressListener) {
    if (inputFd < 0 || outputFd < 0) return -1;

    struct archive* reader = nullptr;
    try {
    jclass listenerClass = progressListener == nullptr ? nullptr : env->GetObjectClass(progressListener);
    jmethodID progressMethod = listenerClass == nullptr ? nullptr :
        env->GetMethodID(listenerClass, "onProgress", "(J)V");
    if (env->ExceptionCheck()) return -6;

    if (::lseek(inputFd, 0, SEEK_SET) < 0 && errno != ESPIPE) return -2;
    if (::lseek(outputFd, 0, SEEK_SET) < 0) return -2;
    if (::ftruncate(outputFd, 0) != 0) return -2;

    reader = archive_read_new();
    if (reader == nullptr) return -2;
    archive_read_support_format_rar(reader);
    archive_read_support_format_rar5(reader);

    FdReader input{inputFd, std::vector<unsigned char>(kIoBufferBytes)};
    if (archive_read_open(reader, &input, readerOpen, readerRead, readerClose) != ARCHIVE_OK) {
        archive_read_free(reader);
        return -3;
    }

    bool selected = false;
    jlong extracted = 0;
    jlong lastProgress = 0;
    std::vector<unsigned char> buffer(kIoBufferBytes);
    struct archive_entry* entry = nullptr;
    int status = ARCHIVE_OK;

    while ((status = archive_read_next_header(reader, &entry)) == ARCHIVE_OK) {
        const char* rawName = archive_entry_pathname_utf8(entry);
        if (rawName == nullptr) rawName = archive_entry_pathname(entry);
        if (!safeEntryName(rawName)) {
            archive_read_free(reader);
            return -4;
        }
        if (!isDatabaseName(rawName)) {
            archive_read_data_skip(reader);
            continue;
        }
        if (archive_entry_filetype(entry) != AE_IFREG ||
            archive_entry_symlink(entry) != nullptr ||
            archive_entry_hardlink(entry) != nullptr) {
            archive_read_free(reader);
            return -4;
        }
        if (archive_entry_is_encrypted(entry) == 1) {
            archive_read_free(reader);
            return -5;
        }
        if (archive_entry_size_is_set(entry) && archive_entry_size(entry) < 0) {
            archive_read_free(reader);
            return -7;
        }

        selected = true;
        for (;;) {
            const la_ssize_t count = archive_read_data(reader, buffer.data(), buffer.size());
            if (count == 0) break;
            if (count < 0) {
                archive_read_free(reader);
                return -5;
            }
            if (extracted > std::numeric_limits<jlong>::max() - count) {
                archive_read_free(reader);
                return -7;
            }
            const size_t amount = static_cast<size_t>(count);
            if (!writeFully(outputFd, buffer.data(), amount)) {
                archive_read_free(reader);
                return -8;
            }
            extracted += static_cast<jlong>(count);
            if (extracted - lastProgress >= static_cast<jlong>(kIoBufferBytes)) {
                lastProgress = extracted;
                notifyProgress(env, progressListener, progressMethod, extracted);
                if (env->ExceptionCheck()) {
                    archive_read_free(reader);
                    return -6;
                }
            }
        }
        break;
    }

    archive_read_free(reader);
    reader = nullptr;
    if (env->ExceptionCheck()) return -6;
    if (!selected) return -9;
    if (::fsync(outputFd) != 0) return -8;
    if (extracted > 0 && extracted != lastProgress) {
        notifyProgress(env, progressListener, progressMethod, extracted);
        if (env->ExceptionCheck()) return -6;
    }
    return extracted;
    } catch (const std::bad_alloc&) {
        if (reader != nullptr) archive_read_free(reader);
        return -10;
    } catch (...) {
        if (reader != nullptr) archive_read_free(reader);
        return -11;
    }
}
