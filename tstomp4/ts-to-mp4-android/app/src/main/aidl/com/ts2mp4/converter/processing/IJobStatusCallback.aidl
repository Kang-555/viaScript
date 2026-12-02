package com.ts2mp4.converter.processing;

oneway interface IJobStatusCallback {
    void onStateChanged(String stateJson);
}
