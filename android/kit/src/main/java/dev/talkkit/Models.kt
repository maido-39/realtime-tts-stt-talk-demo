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

    private const val IRODORI =
        "https://huggingface.co/Ryoppi/Irodori-TTS-v4.1-Small-MF-ONNX-int8/resolve/c4c1c3731c59b46bf76ea4d33f2e05fcc37c3c52/"
    private const val IRODORI_EXTRA =
        "https://huggingface.co/ryusei-46/Irodori-TTS-v4.1-ONNX-WebGPU/resolve/8259696dc5e4a408b4aed2e9f8e08f69d2e7af33/"

    /** Irodori-TTS v4.1 Small-MF (MIT), for voice presets. Kept in their own folder. */
    val irodori = listOf(
        Asset("text_encoder_int8.onnx", IRODORI + "text_encoder_int8.onnx", 555363395, "1d1802b7ac4abbb8fac46a5086dab934f309020ec7cc6cf360099915943f6528"),
        Asset("duration.onnx", IRODORI + "duration.onnx", 87172678, "b807f0e9a3e86bce4fd4324db6da2ded1627f6af3ed155b918e249f2fde50809"),
        Asset("context_kv.onnx", IRODORI + "context_kv.onnx", 220370315, "e2a0851dab34612e1676a81316b6bc0de0ded6de27c78b8a740d6338c229adb3"),
        Asset("dit_step_int8.onnx", IRODORI + "dit_step_int8.onnx", 319814013, "b1364a5fa2012ce6556f251533772c854059bee44bdb14e2500a0d5771e0fb9b"),
        Asset("fast_decoder_24k.onnx", IRODORI + "fast_decoder_24k.onnx", 43714283, "19c6a76cdd82609d01db3b4cad61096c96bc39a7cd452c3608aa73539ff941f2"),
        Asset("speaker_encoder.onnx", IRODORI + "speaker_encoder.onnx", 242880837, "ecfa3a47f0a5bde19a4fcdca46d27fe51da97fbf68897476dca313017931945f"),
        Asset("tokenizer.json", IRODORI + "tokenizer/tokenizer.json", 6718495, "6a0734cf21c802169defaffe719bc2ef12bb9d0be37e54b61ed27aa89394723d"),
        Asset("dac_encoder.onnx", IRODORI_EXTRA + "shared/dac_encoder.onnx", 940694, "f13182fd56b22703a82dd539346f03eecea6807ff63e6ddc7aa77db48d0d6895"),
        Asset("dac_encoder.onnx.data", IRODORI_EXTRA + "shared/dac_encoder.onnx.data", 54697984, "1d055122fe858b3d6d0522f7380289c6d387577b48da089c662257d00f2bcba5"),
        Asset("forced_splits.json", IRODORI_EXTRA + "tokenizer/forced_splits.json", 1800, "39752fa2f04027f5c28eea25e94cb634a83ead117a8b478c1850aa329e7aa779"),
    )
}
