package com.ts2mp4.converter.processing;

import com.ts2mp4.converter.processing.IJobStatusCallback;

interface IMediaProcessingService {
    String getCurrentState();
    boolean isJobRunning();
    void cancelCurrentJob();
    void registerCallback(IJobStatusCallback callback);
    void unregisterCallback(IJobStatusCallback callback);
}
