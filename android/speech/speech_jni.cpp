// The few calls of speech.cpp's C API (speech.h) that the app needs. Text crosses as UTF-8 bytes.
#include <jni.h>
#include <speech.h>

#include <string>
#include <vector>

namespace {

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    std::string s(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, s.size(), reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

bool failed(JNIEnv * env, speech_status status) {
    if (status == SPEECH_OK) return false;
    const std::string message = std::string(speech_status_name(status)) + ": " + speech_last_error();
    env->ThrowNew(env->FindClass("java/lang/RuntimeException"), message.c_str());
    return true;
}

speech_load_params * params(JNIEnv * env, jbyteArray device, jint threads) {
    speech_load_params * p = nullptr;
    if (failed(env, speech_load_params_new(&p))) return nullptr;
    if (failed(env, speech_load_params_set_device(p, utf8(env, device).c_str())) ||
        failed(env, speech_load_params_set_threads(p, threads))) {
        speech_load_params_free(p);
        return nullptr;
    }
    return p;
}

int collect(const float * samples, size_t n, void * out) {
    auto * audio = static_cast<std::vector<float> *>(out);
    audio->insert(audio->end(), samples, samples + n);
    return 0;
}

}  // namespace

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_dev_talkkit_SpeechCpp_##name

/** The name of the first GPU, or null without one. */
JNI(jstring, gpu)(JNIEnv * env, jobject) {
    for (size_t i = 0; i < speech_device_count(); i++) {
        speech_device_kind kind;
        if (speech_device_get_kind(i, &kind) == SPEECH_OK && kind != SPEECH_DEVICE_CPU) {
            return env->NewStringUTF(speech_device_name(i));
        }
    }
    return nullptr;
}

JNI(jlong, load)(JNIEnv * env, jobject, jbyteArray model, jbyteArray device, jint threads) {
    speech_load_params * p = params(env, device, threads);
    if (!p) return 0;
    speech_model * loaded = nullptr;
    const speech_status status = speech_model_load(utf8(env, model).c_str(), p, &loaded);
    speech_load_params_free(p);
    return failed(env, status) ? 0 : reinterpret_cast<jlong>(loaded);
}

/** Analyses the reference recording once and writes the voice file. */
JNI(void, makeVoice)(JNIEnv * env, jobject, jbyteArray model, jbyteArray wav, jbyteArray out) {
    failed(env, speech_voice_make(utf8(env, model).c_str(), utf8(env, wav).c_str(), utf8(env, out).c_str(), nullptr));
}

JNI(void, addVoice)(JNIEnv * env, jobject, jlong model, jbyteArray name, jbyteArray path) {
    failed(env, speech_voice_add(reinterpret_cast<speech_model *>(model), utf8(env, name).c_str(), utf8(env, path).c_str()));
}

JNI(jfloatArray, speak)(JNIEnv * env, jobject, jlong model, jbyteArray text, jbyteArray voice, jbyteArray decoder, jlong seed) {
    speech_request * request = nullptr;
    if (failed(env, speech_request_new(reinterpret_cast<speech_model *>(model), &request))) return nullptr;
    std::vector<float> audio;
    speech_option voice_option, decoder_option, seed_option;
    const bool ok =
        !failed(env, speech_request_set_text(request, utf8(env, text).c_str())) &&
        !failed(env, speech_option_from_name("voice", &voice_option)) &&
        !failed(env, speech_request_set_string(request, voice_option, utf8(env, voice).c_str())) &&
        !failed(env, speech_option_from_name("codec_decoder", &decoder_option)) &&
        !failed(env, speech_request_set_string(request, decoder_option, utf8(env, decoder).c_str())) &&
        !failed(env, speech_option_from_name("seed", &seed_option)) &&
        !failed(env, speech_request_set_int(request, seed_option, seed)) &&
        !failed(env, speech_synthesize(request, collect, &audio));
    speech_request_free(request);
    if (!ok) return nullptr;
    jfloatArray result = env->NewFloatArray(audio.size());
    if (result) env->SetFloatArrayRegion(result, 0, audio.size(), audio.data());
    return result;
}

JNI(void, free)(JNIEnv *, jobject, jlong model) {
    speech_model_free(reinterpret_cast<speech_model *>(model));
}
