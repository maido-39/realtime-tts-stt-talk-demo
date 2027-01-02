package dev.talkkit

/** Pinned model files. The NPU ones are compiled for the Snapdragon 8 Gen 3 (SM8650) only. */
object Models {
    const val NPU_SOC = "SM8650"

    val senseVoice = Asset(
        name = "sense-voice.tar.bz2",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models-qnn-binary/" +
            "sherpa-onnx-qnn-SM8650-binary-10-seconds-sense-voice-zh-en-ja-ko-yue-2024-07-17-int8.tar.bz2",
        size = 162343933,
        sha256 = "545d249f906fbf476b6c4bc6289156e424d88b1d6f8f175b57ce95fa5ce6613d",
        unpack = listOf("model.bin", "tokens.txt"),
    )

    /** A community build (Apache-2.0), not published by Google or Qualcomm. */
    val gemmaNpu = Asset(
        name = "gemma-4-e2b-sm8650.litertlm",
        url = "https://huggingface.co/dfkozlov/gemma-4-E2B-it-litert-lm/resolve/fde09187b2abd64a74aaf9459aa2b23f341289c4/" +
            "gemma-4-E2B-it_Qualcomm_SM8650.litertlm",
        size = 2559364213,
        sha256 = "822b8e98fa1ca79768a8d38b596e6e92653488422f97c9619ca24cc539036124",
    )

    /** Larger, and the one whose author tested it with this app's runtime version. Also a community build. */
    val gemmaBigNpu = Asset(
        name = "gemma-4-e4b-sm8650.litertlm",
        url = "https://huggingface.co/OliverUlm/gemma-4-E4B-it-qat-sm8650-litertlm/resolve/b083270a24f1e4d81c0b5e66a21a196d02f742f6/" +
            "gemma-4-E4B-it-QAT_sm8650.litertlm",
        size = 3382758578,
        sha256 = "3d4e38f4abd2600e8773e491bc561a2ff4773e0c55912e08c8486795917d5277",
    )

    val lfmCpu = Asset(
        name = "lfm2.5-1.2b-jp-cpu.litertlm",
        url = "https://huggingface.co/litert-community/LFM2.5-1.2B-JP-202606/resolve/4597970f24e4312910fb6c04c875243c994018fe/" +
            "LFM2.5-1.2B-JP-202606_int8_ekv2048.litertlm",
        size = 1214513152,
        sha256 = "d9dd8077bb4777bcd28e9ddeb5e68828eb5b88b13d479aa45ecc3da5324f6a82",
    )

    /**
     * DeNA's 4-step distillation of Aratako's Irodori-TTS v5 Small (both MIT), converted for speech.cpp. It holds
     * three decoders of different speed, which the app chooses between by timing them on the phone.
     */
    val irodori = listOf(
        Asset(
            name = "irodori-v5-pdd4-q4.gguf",
            url = "https://huggingface.co/sakasegawa/Irodori-TTS-v5-Small-PDD-4step-GGUF/resolve/555e378bc9b97d75ea17888bfc2c03dcd256d479/" +
                "Irodori-TTS-1.3B-PDD-4step-v5-Q4_K.gguf",
            size = 1215863200,
            sha256 = "dbd1248acc1fc572f4e1a7bfb4fe420e442d92b5580d2a4829a7555204791abf",
        ),
    )
}
