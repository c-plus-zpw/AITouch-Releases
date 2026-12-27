package com.dsh.aitouch;

/** 定时后台下载的进程内状态，供安装器页面在重入时判断“已在后台下载”。 */
final class SupportBg {
    static final int PHASE_RUNNING = 1;
    static final int PHASE_DONE = 2;
    static final int PHASE_ERROR = 3;

    static volatile boolean running;
    static volatile int mode;
    static volatile int phase;
    static volatile String status = "";
    static volatile String detail = "";
    static volatile String error = "";
    static volatile String savedName = "";
    static volatile long done;
    static volatile long total;

    private SupportBg() {
    }

    static void start(int m) {
        running = true;
        mode = m;
        phase = PHASE_RUNNING;
        status = "正在准备后台下载";
        detail = "由系统到点任务启动";
        error = "";
        savedName = "";
        done = 0;
        total = 0;
    }

    static void finish(int phaseValue, String s, String d) {
        running = false;
        phase = phaseValue;
        status = s == null ? "" : s;
        detail = d == null ? "" : d;
    }
}
