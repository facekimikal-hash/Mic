package com.micinject.app;

interface IMicService {
    void destroy() = 16777114;
    String start(int seconds) = 1;
    String stop() = 2;
    String diagnose() = 3;
    String grant() = 4;
}
