package com.hmdp.utils;

public interface ILock {

    boolean trylock(Long timeoutSec);

    void unlock();

}
