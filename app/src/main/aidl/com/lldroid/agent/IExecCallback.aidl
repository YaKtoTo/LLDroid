package com.lldroid.agent;

oneway interface IExecCallback {
    void onOutput(String chunk, boolean stderr);
}
