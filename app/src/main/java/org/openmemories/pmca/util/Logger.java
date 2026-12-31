package org.openmemories.pmca.util;

public interface Logger {
    void log(String message);

    default void progress(String message, int percent) {
        log(message + " " + percent + "%");
    }

    Logger STDOUT = System.out::println;
}
