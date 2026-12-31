/*
 * UnRAR source code may be used in any software to handle
 * RAR archives without limitations free of charge, but cannot be
 * used to develop RAR (WinRAR) compatible archiver and to
 * re-create RAR compression algorithm, which is proprietary.
 * Distribution of modified UnRAR source code in separate form or
 * as a part of other software is permitted, provided that
 * full text of this paragraph, starting from "UnRAR source code"
 * words, is included in license, or in documentation if license
 * is not available, and in source code comments of resulting package.
 */
#include <jni.h>
#include "rar.hpp"
#include "dll.hpp"
#include "sha256.hpp"

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cwctype>
#include <limits>
#include <mutex>
#include <new>
#include <string>
#include <sys/types.h>
#include <unistd.h>

static_assert(sizeof(off_t) >= 8, "UnRAR Android build must use 64-bit file offsets.");

namespace {
constexpr uint64_t kCallbackChunkLimit = 1024ULL * 1024ULL;
constexpr uint64_t kMaximumDictionaryKiB = 1024ULL * 1024ULL;

struct ExtractContext {
    JavaVM* vm = nullptr;
    jobject listener = nullptr;
    jmethodID progressMethod = nullptr;
    int outputFd = -1;
    uint64_t maxOutputBytes = 0;
    bool prefixReached = false;
    uint64_t extracted = 0;
    uint64_t nextProgress = kCallbackChunkLimit;
    std::atomic<int> error{0};
    std::mutex outputMutex;
    sha256_context digest{};
};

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

int notifyProgress(ExtractContext* context) {
    if (context->listener == nullptr || context->progressMethod == nullptr) return 0;

    JNIEnv* env = nullptr;
    bool attached = false;
    const jint state = context->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (context->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return -13;
        attached = true;
    } else if (state != JNI_OK) {
        return -13;
    }

    env->CallVoidMethod(context->listener, context->progressMethod,
                        static_cast<jlong>(context->extracted));
    int result = 0;
    if (env->ExceptionCheck()) {
        jthrowable thrown = env->ExceptionOccurred();
        env->ExceptionClear();
        jclass cancellationClass = env->FindClass("java/util/concurrent/CancellationException");
        if (cancellationClass != nullptr && thrown != nullptr &&
            env->IsInstanceOf(thrown, cancellationClass)) {
            result = -6;
        } else {
            result = -13;
        }
        if (cancellationClass != nullptr) env->DeleteLocalRef(cancellationClass);
        if (thrown != nullptr) env->DeleteLocalRef(thrown);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (attached) context->vm->DetachCurrentThread();
    return result;
}

int unrarCallback(UINT message, LPARAM userData, LPARAM p1, LPARAM p2) {
    auto* context = reinterpret_cast<ExtractContext*>(static_cast<uintptr_t>(userData));
    if (context == nullptr) return -1;

    if (message == UCM_LARGEDICT) {
        // UnRAR reports dictionary sizes in KiB. Permit dictionaries up to 1 GiB.
        return static_cast<uint64_t>(p1) <= kMaximumDictionaryKiB ? 1 : 0;
    }

    if (message == UCM_CHANGEVOLUME) {
        // SAF extraction currently receives one archive document, not a volume picker.
        return static_cast<int>(p2) == RAR_VOL_NOTIFY ? 1 : -1;
    }

    if (message != UCM_PROCESSDATA) return 1;
    if (context->error != 0) return -1;

    const auto* data = reinterpret_cast<const unsigned char*>(static_cast<uintptr_t>(p1));
    if (data == nullptr || p2 <= 0) {
        context->error = -8;
        return -1;
    }

    std::lock_guard<std::mutex> lock(context->outputMutex);
    size_t remaining = static_cast<size_t>(p2);
    const unsigned char* cursor = data;
    while (remaining > 0U) {
        if (context->maxOutputBytes > 0U &&
            context->extracted >= context->maxOutputBytes) {
            context->prefixReached = true;
            return -1; // Stop UnRAR after the requested prefix; do not decode the remainder.
        }
        size_t amount = std::min(remaining, static_cast<size_t>(kCallbackChunkLimit));
        if (context->maxOutputBytes > 0U) {
            const uint64_t allowed = context->maxOutputBytes - context->extracted;
            amount = static_cast<size_t>(std::min<uint64_t>(amount, allowed));
        }
        if (context->extracted > std::numeric_limits<uint64_t>::max() - amount) {
            context->error = -7;
            return -1;
        }
        if (!writeFully(context->outputFd, cursor, amount)) {
            context->error = -8;
            return -1;
        }
        sha256_process(&context->digest, cursor, amount);
        context->extracted += amount;
        cursor += amount;
        remaining -= amount;
        if (context->maxOutputBytes > 0U &&
            context->extracted >= context->maxOutputBytes) {
            context->prefixReached = true;
            break;
        }
    }

    if (context->extracted >= context->nextProgress) {
        context->nextProgress =
            context->extracted > std::numeric_limits<uint64_t>::max() - kCallbackChunkLimit
                ? std::numeric_limits<uint64_t>::max()
                : context->extracted + kCallbackChunkLimit;
        const int progressResult = notifyProgress(context);
        if (progressResult != 0) {
            context->error = progressResult;
            return -1;
        }
    }
    return context->prefixReached ? -1 : 1;
}

bool safeEntryName(const std::wstring& rawName) {
    if (rawName.empty()) return false;
    std::wstring name = rawName;
    std::replace(name.begin(), name.end(), L'\\', L'/');
    if (name.front() == L'/' || name.find(L':') != std::wstring::npos) return false;

    size_t start = 0;
    while (start <= name.size()) {
        const size_t end = name.find(L'/', start);
        const std::wstring component = name.substr(
            start, end == std::wstring::npos ? std::wstring::npos : end - start);
        if (component == L".." || component == L".") return false;
        if (end == std::wstring::npos) break;
        start = end + 1U;
    }
    return true;
}

bool isDatabaseName(const std::wstring& rawName) {
    const size_t slash = rawName.find_last_of(L"/\\");
    const std::wstring base = slash == std::wstring::npos ? rawName : rawName.substr(slash + 1U);
    const size_t dot = base.find_last_of(L'.');
    if (dot == std::wstring::npos) return false;
    std::wstring extension = base.substr(dot + 1U);
    std::transform(extension.begin(), extension.end(), extension.begin(),
                   [](wchar_t value) { return static_cast<wchar_t>(std::towlower(value)); });
    return extension == L"db" || extension == L"sqlite" || extension == L"sqlite3";
}

jlong extractArchive(JNIEnv* env, jint inputFd, jint outputFd, jobject listener,
                     bool databaseOnly, jbyteArray digestOutput, uint64_t maxOutputBytes = 0) {
    if (inputFd < 0 || outputFd < 0 || digestOutput == nullptr ||
        env->GetArrayLength(digestOutput) < SHA256_DIGEST_SIZE) return -1;

    if (::lseek(inputFd, 0, SEEK_SET) < 0 || ::lseek(outputFd, 0, SEEK_SET) < 0 ||
        ::ftruncate(outputFd, 0) != 0) return -2;

    ExtractContext context;
    context.outputFd = outputFd;
    context.maxOutputBytes = maxOutputBytes;
    sha256_init(&context.digest);
    if (env->GetJavaVM(&context.vm) != JNI_OK) return -6;
    if (listener != nullptr) {
        context.listener = env->NewGlobalRef(listener);
        if (context.listener == nullptr) return -10;
        jclass listenerClass = env->GetObjectClass(listener);
        context.progressMethod = env->GetMethodID(listenerClass, "onProgress", "(J)V");
        env->DeleteLocalRef(listenerClass);
        if (env->ExceptionCheck() || context.progressMethod == nullptr) {
            env->ExceptionClear();
            env->DeleteGlobalRef(context.listener);
            return -6;
        }
    }

    // UnRAR's file API seeks, so use procfs to reopen the already-authorized SAF FD.
    const std::string archivePath = "/proc/self/fd/" + std::to_string(inputFd);
    RAROpenArchiveDataEx openData{};
    openData.ArcName = const_cast<char*>(archivePath.c_str());
    openData.OpenMode = RAR_OM_EXTRACT;
    openData.Callback = unrarCallback;
    openData.UserData = static_cast<LPARAM>(reinterpret_cast<uintptr_t>(&context));
    openData.MaxAllocate = 0;
    openData.MaxDiskWrite = 0;
    openData.MaxRuntime = 0;

    HANDLE archive = RAROpenArchiveEx(&openData);
    if (archive == nullptr) {
        if (context.listener != nullptr) env->DeleteGlobalRef(context.listener);
        if (openData.OpenResult == ERAR_NO_MEMORY) return -10;
        if (openData.OpenResult == ERAR_BAD_PASSWORD || openData.OpenResult == ERAR_MISSING_PASSWORD) return -5;
        return -3;
    }

    jlong result = -9;
    bool selected = false;
    try {
        for (;;) {
            RARHeaderDataEx header{};
            const int headerStatus = RARReadHeaderEx(archive, &header);
            if (headerStatus == ERAR_END_ARCHIVE) break;
            if (headerStatus != ERAR_SUCCESS) {
                result = -3;
                break;
            }

            const std::wstring entryName(header.FileNameW);
            if (!safeEntryName(entryName) || header.RedirType != 0U) {
                result = -4;
                break;
            }
            if ((header.Flags & RHDF_DIRECTORY) != 0U) {
                if (RARProcessFile(archive, RAR_SKIP, nullptr, nullptr) != ERAR_SUCCESS) {
                    result = -3;
                    break;
                }
                continue;
            }

            const bool matches = databaseOnly ? isDatabaseName(entryName) : true;
            if (!matches) {
                if (RARProcessFile(archive, RAR_SKIP, nullptr, nullptr) != ERAR_SUCCESS) {
                    result = -3;
                    break;
                }
                continue;
            }

            if ((header.Flags & RHDF_ENCRYPTED) != 0U) {
                result = -5;
                break;
            }
            if ((header.Flags & (RHDF_SPLITBEFORE | RHDF_SPLITAFTER)) != 0U) {
                result = -12;
                break;
            }

            // Combine UnRAR's high and low words; archive entry lengths are 64-bit.
            const uint64_t unpackedSize =
                (static_cast<uint64_t>(header.UnpSizeHigh) << 32U) |
                static_cast<uint64_t>(header.UnpSize);
            (void)unpackedSize;

            selected = true;
            const int processStatus = RARProcessFile(archive, RAR_EXTRACT, nullptr, nullptr);
            if (context.prefixReached) {
                result = static_cast<jlong>(context.extracted);
            } else if (context.error != 0) {
                result = context.error;
            } else if (processStatus == ERAR_SUCCESS) {
                result = static_cast<jlong>(context.extracted);
            } else if (processStatus == ERAR_NO_MEMORY) {
                result = -10;
            } else if (processStatus == ERAR_BAD_PASSWORD || processStatus == ERAR_MISSING_PASSWORD) {
                result = -5;
            } else if (processStatus == ERAR_BAD_DATA) {
                result = -14; // UnRAR's archive CRC/data-integrity verification failed.
            } else {
                result = -3;
            }
            break;
        }
    } catch (const std::bad_alloc&) {
        result = -10;
    } catch (...) {
        result = -11;
    }

    const int closeStatus = RARCloseArchive(archive);
    if (context.error != 0) result = context.error;
    if (result >= 0 && context.extracted > 0U) {
        const int progressResult = notifyProgress(&context);
        if (progressResult != 0) result = progressResult;
    }
    if (context.listener != nullptr) env->DeleteGlobalRef(context.listener);
    if (!selected && result == -9) return -9;
    if (result < 0) return result;
    if (!context.prefixReached && closeStatus != ERAR_SUCCESS) return -3;
    if (::fsync(outputFd) != 0) return -8;

    unsigned char digest[SHA256_DIGEST_SIZE];
    sha256_done(&context.digest, digest);
    env->SetByteArrayRegion(digestOutput, 0, SHA256_DIGEST_SIZE,
                            reinterpret_cast<const jbyte*>(digest));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -6;
    }
    return static_cast<jlong>(context.extracted);
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeRarFormatCapabilities(JNIEnv*, jobject) {
    return 3; // Official UnRAR source handles both RAR4 and RAR5.
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeArchiveSizeWidthBits(JNIEnv*, jobject) {
    return static_cast<jint>(sizeof(off_t) * 8U);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeExtractSqlite(
    JNIEnv* env, jobject, jint inputFd, jint outputFd, jobject progressListener,
    jboolean databaseOnly, jbyteArray digestOutput) {
    return extractArchive(env, inputFd, outputFd, progressListener,
                          databaseOnly == JNI_TRUE, digestOutput);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_domain_importer_NativeRarExtractor_nativeExtractSqlitePrefix(
    JNIEnv* env, jobject, jint inputFd, jint outputFd, jbyteArray digestOutput,
    jlong maxOutputBytes) {
    if (maxOutputBytes <= 0) return -1;
    return extractArchive(env, inputFd, outputFd, nullptr, true, digestOutput,
                          static_cast<uint64_t>(maxOutputBytes));
}
