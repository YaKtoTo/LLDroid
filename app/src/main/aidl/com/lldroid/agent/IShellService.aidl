package com.lldroid.agent;

// Аналог dev.rikka.shizuku.IUserService. Сервер дёргает destroy/exit только
// при unbind-remove — мы его не вызываем, поэтому коды смещены вниз
// (новый aidl ограничивает id сверху 16777114). exec согласован между
// нашим proxy и stub.
interface IShellService {
    void exit() = 16777113;
    void destroy() = 16777114;
    String exec(String command, String workDir, int timeoutMs) = 16777112;
}
