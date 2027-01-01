# 휴대폰 학습 (진행 중, 앱에는 아직 없음)

`export_train.py`는 chibi-tts의 학습 손실을 ONNX Runtime Training 1.17.1 그래프로 바꾸고 몇 스텝을 돌려 봅니다.
STFT와 복소수 연산, ConvTranspose, flip, searchsorted는 학습 기울기가 없어 실수 행렬 연산으로 바꿉니다.

- 준비: chibi-tts(3434ee5)를 `r/`에, 공개 체크포인트(simulacra-inc/chibi-tts의 `base/`)를 `base/`에 둡니다.
  Python 3.11, `onnxruntime-training==1.17.1 torch==2.2.2 onnx==1.15.0 "numpy<2" safetensors`.
- 2027-01-01 PC(4스레드) 결과: 원본과 바꾼 손실 61.4138 / 61.4139, 4문장×3초 배치 한 스텝 약 0.53초.
- 빠진 것: 판별기(GAN) 손실. 휴대폰 실행, 교사 음성 생성, 정렬·F0 추출, 학습한 모델의 앱 추론.
