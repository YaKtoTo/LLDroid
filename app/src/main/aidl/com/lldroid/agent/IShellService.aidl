package com.lldroid.agent;

import com.lldroid.agent.IExecCallback;

// Совместимо с dev.rikka.shizuku.IUserService: destroy/exit должны совпадать
// с transaction id Shizuku. exec/execStream/cancel — наши методы; id держим
// ниже служебных, чтобы не упираться в верхнюю границу AIDL.
interface IShellService {
    void exit() = 16777113;
    void destroy() = 16777114;
    String exec(String command, String workDir, int timeoutMs) = 16777112;
    int execStream(String command, String workDir, int timeoutMs, IExecCallback cb) = 16777111;
    void cancel() = 16777110;
}
