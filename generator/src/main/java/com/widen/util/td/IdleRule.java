package com.widen.util.td;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides whether a thread is idle: parked in a server or pool library, or in a selector, poll, or accept wait.
 */
final class IdleRule
{
    private static final List<String> LIBRARY_PREFIXES = Arrays.asList(
            "org.eclipse.jetty.", "org.apache.tomcat.", "org.apache.catalina.", "io.netty.", "com.zaxxer.hikari.");

    /** The {@code class#method} keys of the native waits a {@code RUNNABLE} thread idles in, on Java 8 and later. */
    private static final Set<String> NATIVE_WAITS = new HashSet<>(Arrays.asList(
            "sun.nio.ch.EPoll#wait",
            "sun.nio.ch.EPollArrayWrapper#epollWait",
            "sun.nio.ch.KQueue#poll",
            "sun.nio.ch.KQueueArrayWrapper#kevent0",
            "sun.nio.ch.WEPoll#wait",
            "sun.nio.ch.WindowsSelectorImpl$SubSelector#poll0",
            "sun.nio.ch.Net#poll",
            "sun.nio.ch.Net#accept",
            "sun.nio.ch.ServerSocketChannelImpl#accept0",
            "java.net.PlainSocketImpl#socketAccept",
            "io.netty.channel.epoll.Native#epollWait",
            "io.netty.channel.epoll.Native#epollWait0",
            "io.netty.channel.kqueue.Native#keventWait"));

    private final List<String> libraryPrefixes;

    /**
     * @param idleLibraryPrefixes package prefixes of server and pool libraries to add to the built-in ones
     */
    IdleRule(List<String> idleLibraryPrefixes) {
        List<String> libraryPrefixes = new ArrayList<>(LIBRARY_PREFIXES);
        libraryPrefixes.addAll(idleLibraryPrefixes);
        this.libraryPrefixes = libraryPrefixes;
    }

    /**
     * True when the stack is empty, when the thread is {@code RUNNABLE} and its top frame is a selector, poll, or
     * accept wait in {@link #NATIVE_WAITS} whatever the frames below it, or when the thread is {@code WAITING} or
     * {@code TIMED_WAITING} and no frame of its stack is application code. A {@code BLOCKED} thread is never idle.
     */
    boolean idle(Thread.State state, StackTraceElement[] stack) {
        if (stack.length == 0) {
            return true;
        }
        if (state == Thread.State.RUNNABLE) {
            return NATIVE_WAITS.contains(StackFilter.callKey(stack[0]));
        }
        if (state != Thread.State.WAITING && state != Thread.State.TIMED_WAITING) {
            return false;
        }
        for (StackTraceElement frame : stack) {
            String className = frame.getClassName();
            if (!StackFilter.isJdk(className) && !StackFilter.startsWithAny(className, libraryPrefixes)) {
                return false;
            }
        }
        return true;
    }
}
