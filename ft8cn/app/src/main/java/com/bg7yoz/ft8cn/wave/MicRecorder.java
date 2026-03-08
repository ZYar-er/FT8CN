package com.bg7yoz.ft8cn.wave;
/**
 * 使用Mic录音的操作。
 * @author BGY70Z
 * @date 2023-03-20
 */

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import com.bg7yoz.ft8cn.GeneralVariables;
import com.bg7yoz.ft8cn.R;
import com.bg7yoz.ft8cn.ui.ToastMessage;

public class MicRecorder {
    private static final String TAG = "MicRecorder";
    private int bufferSize = 0;//最小缓冲区大小（字节）
    private static final int TARGET_SAMPLE_RATE = 12000;//目标采样率
    // 候选采样率，优先12000Hz，若不支持则依次尝试，录音后重采样到12000Hz
    private static final int[] CANDIDATE_SAMPLE_RATES = {12000, 48000, 44100, 16000};
    private static final int channelConfig = AudioFormat.CHANNEL_IN_MONO; //单声道
    // 使用PCM_16BIT，兼容性优于ENCODING_PCM_FLOAT，在Android 15/iQOO等设备上更稳定
    private static final int audioFormat = AudioFormat.ENCODING_PCM_16BIT; //量化位数

    private AudioRecord audioRecord = null;//AudioRecord对象
    private int actualSampleRate = TARGET_SAMPLE_RATE;//实际使用的采样率
    private boolean isRunning = false;//是否处于录音的状态。
    private OnDataListener onDataListener;

    public interface OnDataListener{
        void onDataReceived(float[] data,int len);
    }

    @SuppressLint("MissingPermission")
    public MicRecorder(){
        initAudioRecord();
    }

    /**
     * 依次尝试候选采样率，使用AudioSource.MIC初始化AudioRecord。
     * 若12000Hz不被支持，则尝试48000/44100/16000Hz，后续录音时重采样到12000Hz。
     */
    @SuppressLint("MissingPermission")
    private void initAudioRecord() {
        for (int rate : CANDIDATE_SAMPLE_RATES) {
            int minBufSize = AudioRecord.getMinBufferSize(rate, channelConfig, audioFormat);
            if (minBufSize == AudioRecord.ERROR_BAD_VALUE || minBufSize == AudioRecord.ERROR) {
                Log.d(TAG, String.format("采样率 %dHz 不支持（getMinBufferSize返回%d）", rate, minBufSize));
                continue;
            }
            // 使用至少2倍最小缓冲区，提高稳定性
            bufferSize = minBufSize * 2;
            Log.d(TAG, String.format("尝试采样率 %dHz，bufferSize=%d 字节", rate, bufferSize));

            AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    channelConfig, audioFormat, bufferSize);

            if (ar.getState() == AudioRecord.STATE_INITIALIZED) {
                audioRecord = ar;
                actualSampleRate = rate;
                Log.d(TAG, String.format("AudioRecord初始化成功：采样率=%dHz，bufferSize=%d字节，state=%d",
                        actualSampleRate, bufferSize, ar.getState()));
                return;
            } else {
                Log.d(TAG, String.format("采样率 %dHz AudioRecord初始化失败，state=%d", rate, ar.getState()));
                ar.release();
            }
        }
        Log.e(TAG, "所有候选采样率均初始化失败！");
    }

    public void start(){
        if (isRunning) return;

        if (audioRecord == null || audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord未初始化，无法开始录音");
            return;
        }

        // short[]缓冲区，大小为bufferSize/2（每个short占2字节 = Short.SIZE/Byte.SIZE）
        int shortBufLen = bufferSize / (Short.SIZE / Byte.SIZE);
        short[] shortBuffer = new short[shortBufLen];

        try {
            audioRecord.startRecording();//开始录音
            Log.d(TAG, String.format("开始录音：采样率=%dHz，recordingState=%d",
                    actualSampleRate, audioRecord.getRecordingState()));
        }catch (Exception e){
            ToastMessage.show(String.format(GeneralVariables.getStringFromResource(
                    R.string.recorder_cannot_record),e.getMessage()));
            Log.e(TAG, "startRecord: "+e.getMessage() );
        }

        isRunning = true;

        new Thread(new Runnable() {
            @Override
            public void run() {
                while (isRunning) {
                    //判断是否处于录音状态，state!=3，说明没有处于录音的状态
                    if (audioRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                        isRunning = false;
                        Log.d(TAG, String.format("录音中断，recordingState=%d", audioRecord.getRecordingState()));
                        break;
                    }

                    //读录音的数据（short格式，单位：short个数）
                    int readResult = audioRecord.read(shortBuffer, 0, shortBufLen);

                    if (readResult < 0) {
                        Log.e(TAG, String.format("录音读取错误，errorCode=%d", readResult));
                        continue;
                    }
                    if (readResult == 0) continue;

                    float[] floatData;
                    if (actualSampleRate == TARGET_SAMPLE_RATE) {
                        // 采样率已是12000Hz，直接将short[]转为float[]（归一化到[-1,1]）
                        floatData = new float[readResult];
                        for (int i = 0; i < readResult; i++) {
                            floatData[i] = shortBuffer[i] / (Short.MAX_VALUE + 1.0f);
                        }
                    } else {
                        // 采样率非12000Hz，使用FT8Resample重采样到12000Hz
                        short[] rawData = new short[readResult];
                        System.arraycopy(shortBuffer, 0, rawData, 0, readResult);
                        floatData = FT8Resample.get32Resample16(rawData, actualSampleRate, TARGET_SAMPLE_RATE, 1);
                        if (floatData == null) {
                            Log.e(TAG, String.format("重采样失败（%dHz -> %dHz）", actualSampleRate, TARGET_SAMPLE_RATE));
                            continue;
                        }
                    }

                    if (onDataListener!=null){
                        onDataListener.onDataReceived(floatData, floatData.length);
                    }
                }
                try {
                    if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop();//停止录音
                    }
                }catch (Exception e){
                    ToastMessage.show(String.format(GeneralVariables.getStringFromResource(
                            R.string.recorder_stop_record_error),e.getMessage()));
                    Log.e(TAG, "stopRecord: "+e.getMessage() );
                }
            }
        }).start();
    }

    /**
     * 停止录音。当录音停止后，监听列表中的监听器全部删除。
     */
    public void stopRecord() {
        isRunning = false;
    }

    public OnDataListener getOnDataListener() {
        return onDataListener;
    }

    public void setOnDataListener(OnDataListener onDataListener) {
        this.onDataListener = onDataListener;
    }
}
