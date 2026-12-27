// Hallan Hot Manager - native core: directory listing, category scan, text file I/O
#include <jni.h>
#include <dirent.h>
#include <sys/stat.h>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <set>
#include <algorithm>
#include <fcntl.h>
#include <unistd.h>
#include <cerrno>
#include <sys/sendfile.h>

static std::string lowerExt(const std::string &n) {
    size_t p = n.rfind('.');
    if (p == std::string::npos) return "";
    std::string e = n.substr(p + 1);
    std::transform(e.begin(), e.end(), e.begin(), [](unsigned char c) { return tolower(c); });
    return e;
}

// 1 images, 2 music, 3 video, 4 documents, 5 archives, 0 other
static int categoryOf(const std::string &name) {
    {   // ignore Android 9-patch resources (abc_*.9.png etc.)
        std::string ln = name;
        std::transform(ln.begin(), ln.end(), ln.begin(), [](unsigned char c) { return tolower(c); });
        if (ln.size() >= 6 && ln.compare(ln.size() - 6, 6, ".9.png") == 0) return 0;
    }
    static const std::set<std::string> img = {"jpg","jpeg","png","gif","webp","bmp","heic"};
    static const std::set<std::string> aud = {"mp3","wav","m4a","aac","ogg","flac","opus","amr","wma"};
    static const std::set<std::string> vid = {"mp4","mkv","3gp","avi","mov","webm","flv","ts","m4v"};
    static const std::set<std::string> doc = {"pdf","doc","docx","xls","xlsx","ppt","pptx","txt","md","csv","rtf","odt"};
    static const std::set<std::string> arc = {"zip","rar","7z","tar","gz","bz2","xz","apk"};
    std::string e = lowerExt(name);
    if (img.count(e)) return 1;
    if (aud.count(e)) return 2;
    if (vid.count(e)) return 3;
    if (doc.count(e)) return 4;
    if (arc.count(e)) return 5;
    return 0;
}

static bool validUtf8(const std::string &s) {
    size_t i = 0, n = s.size();
    while (i < n) {
        unsigned char c = s[i];
        int len = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 0;
        if (!len || i + len > n) return false;
        for (int k = 1; k < len; k++) if ((s[i + k] & 0xC0) != 0x80) return false;
        i += len;
    }
    return true;
}

static jstring toJ(JNIEnv *env, std::string s) {
    if (!validUtf8(s)) for (auto &ch : s) if ((unsigned char) ch > 127) ch = '?';
    return env->NewStringUTF(s.c_str());
}

static std::string fromJ(JNIEnv *env, jstring js) {
    const char *c = env->GetStringUTFChars(js, nullptr);
    std::string s(c ? c : "");
    if (c) env->ReleaseStringUTFChars(js, c);
    return s;
}

static jobjectArray toArray(JNIEnv *env, const std::vector<std::string> &v) {
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray((jsize) v.size(), sc, nullptr);
    for (size_t i = 0; i < v.size(); i++) {
        jstring s = toJ(env, v[i]);
        env->SetObjectArrayElement(arr, (jsize) i, s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

// returns "name\tisDir\tsize\tmtimeMillis"
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hallan_hotmanager_NativeBridge_listDir(JNIEnv *env, jobject, jstring jpath) {
    std::string path = fromJ(env, jpath);
    std::vector<std::string> out;
    if (DIR *d = opendir(path.c_str())) {
        while (dirent *e = readdir(d)) {
            if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..")) continue;
            struct stat st{};
            if (stat((path + "/" + e->d_name).c_str(), &st) != 0) continue;
            out.push_back(std::string(e->d_name) + "\t" + (S_ISDIR(st.st_mode) ? "1" : "0") + "\t" +
                          std::to_string((long long) st.st_size) + "\t" +
                          std::to_string((long long) st.st_mtime * 1000));
        }
        closedir(d);
    }
    return toArray(env, out);
}

static void scan(const std::string &dir, int cat, size_t limit, int depth, std::vector<std::string> &out) {
    if (depth > 12 || out.size() >= limit) return;
    DIR *d = opendir(dir.c_str());
    if (!d) return;
    while (dirent *e = readdir(d)) {
        if (e->d_name[0] == '.') continue;
        std::string full = dir + "/" + e->d_name;
        struct stat st{};
        if (stat(full.c_str(), &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            if (depth == 0 && !strcmp(e->d_name, "Android")) continue;
            scan(full, cat, limit, depth + 1, out);
        } else if (categoryOf(e->d_name) == cat && !(cat == 1 && st.st_size < 4096)) {
            out.push_back(full);
            if (out.size() >= limit) break;
        }
    }
    closedir(d);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hallan_hotmanager_NativeBridge_scanCategory(JNIEnv *env, jobject, jstring jroot, jint cat, jint limit) {
    std::vector<std::string> out;
    scan(fromJ(env, jroot), cat, (size_t) limit, 0, out);
    return toArray(env, out);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_hallan_hotmanager_NativeBridge_categoryOf(JNIEnv *env, jobject, jstring jname) {
    return categoryOf(fromJ(env, jname));
}

// Reads up to maxBytes (caller passes MAX+1 to detect truncation)
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hallan_hotmanager_NativeBridge_readBytes(JNIEnv *env, jobject, jstring jpath, jint maxBytes) {
    FILE *f = fopen(fromJ(env, jpath).c_str(), "rb");
    if (!f) return nullptr;
    std::vector<char> buf((size_t) maxBytes);
    size_t n = fread(buf.data(), 1, buf.size(), f);
    fclose(f);
    jbyteArray arr = env->NewByteArray((jsize) n);
    env->SetByteArrayRegion(arr, 0, (jsize) n, reinterpret_cast<jbyte *>(buf.data()));
    return arr;
}

// Safe write: temp file then rename
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hallan_hotmanager_NativeBridge_writeBytes(JNIEnv *env, jobject, jstring jpath, jbyteArray data) {
    std::string path = fromJ(env, jpath), tmp = path + ".hhm.tmp";
    jsize n = env->GetArrayLength(data);
    jbyte *p = env->GetByteArrayElements(data, nullptr);
    FILE *f = fopen(tmp.c_str(), "wb");
    bool ok = false;
    if (f) {
        ok = fwrite(p, 1, (size_t) n, f) == (size_t) n;
        ok = (fclose(f) == 0) && ok;
    }
    env->ReleaseByteArrayElements(data, p, JNI_ABORT);
    if (ok) ok = rename(tmp.c_str(), path.c_str()) == 0;
    else remove(tmp.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Ultra-fast zero-copy via kernel sendfile() + thread-local 1MB fallback, sequential readahead, progress callback
extern "C" JNIEXPORT jboolean JNICALL
Java_com_hallan_hotmanager_NativeBridge_copyFile(JNIEnv *env, jobject, jstring jsrc, jstring jdst, jobject cb) {
    std::string src = fromJ(env, jsrc), dst = fromJ(env, jdst);
    int in = open(src.c_str(), O_RDONLY);
    if (in < 0) return JNI_FALSE;
    struct stat st{};
    if (fstat(in, &st) != 0) { close(in); return JNI_FALSE; }
    int out = open(dst.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (out < 0) { close(in); return JNI_FALSE; }

    posix_fadvise(in, 0, 0, POSIX_FADV_SEQUENTIAL);
    if (st.st_size > 0) posix_fadvise(in, 0, st.st_size, POSIX_FADV_WILLNEED);

    jclass cc = env->GetObjectClass(cb);
    jmethodID mid = env->GetMethodID(cc, "onBytes", "(J)Z");
    const size_t CHUNK = 1024 * 1024; // 1 MB progress chunks (zero heap alloc churn)
    bool ok = true;
    long long totalCopied = 0;

    bool trySendfile = (sizeof(off_t) >= 8) || (st.st_size >= 0 && st.st_size < 0x7FFF0000LL);
    if (trySendfile && st.st_size > 0) {
        off_t offset = 0;
        while (ok && offset < st.st_size) {
            off_t rem = st.st_size - offset;
            size_t toSend = (size_t) (rem > (off_t) CHUNK ? CHUNK : rem);
            ssize_t sent = sendfile(out, in, &offset, toSend);
            if (sent < 0) {
                if (errno == EINTR) continue;
                // Fallback to read/write loop if filesystem doesn't support sendfile
                lseek(in, offset, SEEK_SET);
                lseek(out, offset, SEEK_SET);
                trySendfile = false;
                break;
            }
            if (sent == 0) break;
            totalCopied += sent;
            if (!env->CallBooleanMethod(cb, mid, (jlong) sent)) ok = false;
        }
    }

    if (ok && (!trySendfile || totalCopied < st.st_size)) {
        static thread_local std::vector<char> tl_buf(CHUNK);
        while (ok) {
            ssize_t n = read(in, tl_buf.data(), CHUNK);
            if (n < 0) { if (errno == EINTR) continue; ok = false; break; }
            if (n == 0) break;
            ssize_t off = 0;
            while (off < n) {
                ssize_t w = write(out, tl_buf.data() + off, (size_t) (n - off));
                if (w < 0) { if (errno == EINTR) continue; ok = false; break; }
                off += w;
            }
            if (!ok) break;
            totalCopied += n;
            if (!env->CallBooleanMethod(cb, mid, (jlong) n)) ok = false;
        }
    }

    if (ok && st.st_size > 0 && totalCopied < st.st_size) {
        ok = false;
    }

    close(in);
    if (ok) {
        struct timespec ts[2] = {st.st_atim, st.st_mtim};
        futimens(out, ts);
    }
    if (close(out) != 0) ok = false;
    if (!ok) unlink(dst.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}

// One walk of the storage: counts per category (1..5) + the newest photos.
struct Stats { long long counts[6] = {0, 0, 0, 0, 0, 0}; std::vector<std::pair<long long, std::string>> img; };

static void prune(Stats &s, size_t keep) {
    std::sort(s.img.begin(), s.img.end(), [](const auto &a, const auto &b) { return a.first > b.first; });
    if (s.img.size() > keep) s.img.resize(keep);
}

static void statWalk(const std::string &dir, int depth, Stats &s) {
    if (depth > 12) return;
    DIR *d = opendir(dir.c_str());
    if (!d) return;
    while (dirent *e = readdir(d)) {
        if (e->d_name[0] == '.') continue;
        std::string full = dir + "/" + e->d_name;
        struct stat st{};
        if (stat(full.c_str(), &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            if (depth == 0 && !strcmp(e->d_name, "Android")) continue;
            statWalk(full, depth + 1, s);
        } else {
            int c = categoryOf(e->d_name);
            if (c == 0 || (c == 1 && st.st_size < 4096)) continue;
            s.counts[c]++;
            if (c == 1) { s.img.emplace_back((long long) st.st_mtime, full); if (s.img.size() > 2000) prune(s, 30); }
        }
    }
    closedir(d);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hallan_hotmanager_NativeBridge_scanStats(JNIEnv *env, jobject, jstring jroot) {
    Stats s;
    statWalk(fromJ(env, jroot), 0, s);
    prune(s, 12);
    std::vector<std::string> out;
    std::string head;
    for (int i = 1; i <= 5; i++) head += std::to_string(s.counts[i]) + (i < 5 ? "," : "");
    out.push_back(head);
    for (auto &p : s.img) out.push_back(p.second);
    return toArray(env, out);
}

static void searchWalk(const std::string &dir, const std::string &q, int depth, size_t limit, std::vector<std::string> &out) {
    if (depth > 14 || out.size() >= limit) return;
    DIR *d = opendir(dir.c_str());
    if (!d) return;
    while (dirent *e = readdir(d)) {
        if (e->d_name[0] == '.') continue;
        std::string name = e->d_name, ln = name;
        std::transform(ln.begin(), ln.end(), ln.begin(), [](unsigned char c) { return tolower(c); });
        std::string full = dir + "/" + name;
        struct stat st{};
        if (stat(full.c_str(), &st) != 0) continue;
        if (ln.find(q) != std::string::npos) { out.push_back(full); if (out.size() >= limit) break; }
        if (S_ISDIR(st.st_mode)) {
            if (depth == 0 && name == "Android") continue;
            searchWalk(full, q, depth + 1, limit, out);
        }
    }
    closedir(d);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_hallan_hotmanager_NativeBridge_searchFiles(JNIEnv *env, jobject, jstring jroot, jstring jq, jint limit) {
    std::string q = fromJ(env, jq);
    std::transform(q.begin(), q.end(), q.begin(), [](unsigned char c) { return tolower(c); });
    std::vector<std::string> out;
    if (!q.empty()) searchWalk(fromJ(env, jroot), q, 0, (size_t) limit, out);
    return toArray(env, out);
}
