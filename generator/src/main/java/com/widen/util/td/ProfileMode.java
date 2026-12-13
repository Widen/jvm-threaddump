package com.widen.util.td;

/**
 * Which sampled threads a {@link JvmThreadDump#profile(ProfileMode) profile} counts. Neither mode counts the thread
 * that generates the profile, or threads that are idle: parked in a server or pool library with no application code
 * on the stack, or in a selector, poll, or accept wait.
 */
public enum ProfileMode
{
    /**
     * Counts threads that are {@code RUNNABLE} and not idle, which approximates where CPU time goes. A thread blocked
     * in a socket or file read, such as {@code sun.nio.ch.NioSocketImpl.read}, also reports {@code RUNNABLE}, so it
     * counts too.
     */
    CPU,
    /**
     * Counts every thread that is not idle, which adds threads that wait on I/O, locks, or other threads while
     * application code is on the stack.
     */
    WALL
}
