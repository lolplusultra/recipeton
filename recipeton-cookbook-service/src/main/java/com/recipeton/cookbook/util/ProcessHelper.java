package com.recipeton.cookbook.util;

/*-
 * #%L
 * recipeton-shared
 * %%
 * Copyright (C) 2021 tincomisc
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */

import org.apache.commons.lang3.SystemUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class ProcessHelper {

    public static final int ON_CLOSE_WAIT_MILLIS = 100;

    public static int exec(String command) throws IOException, InterruptedException {
        return exec(command, null, -1);
    }

    public static int exec(String command, Consumer<String> onConsoleLine) throws IOException, InterruptedException {
        return exec(command, onConsoleLine, -1);
    }

    public static int exec(String command, Consumer<String> onConsoleLine, long timeoutMs) throws IOException, InterruptedException {
        return execCommand(getCmd(command), onConsoleLine, timeoutMs);
    }

    /** Argument-vector execution: image paths and USB strings are never shell code. */
    public static int exec(List<String> command, Consumer<String> onConsoleLine, long timeoutMs) throws IOException, InterruptedException {
        return execCommand(command.toArray(new String[0]), onConsoleLine, timeoutMs);
    }

    private static int execCommand(String[] cmd, Consumer<String> onConsoleLine, long timeoutMs) throws IOException, InterruptedException {

        ProcessBuilder builder = new ProcessBuilder().command(cmd).redirectErrorStream(true);
        //                    .directory(new File(System.getProperty("user.home")));

        Process p = builder.start();
        ExecutorService executorService = null;
        try {
            if (onConsoleLine != null) {
                executorService = Executors.newSingleThreadExecutor();
                executorService.submit(new StreamGobbler(p.getInputStream(), onConsoleLine));
            }

            if (timeoutMs > 0) {
                if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                    p.descendants().forEach(ProcessHandle::destroyForcibly);
                    p.destroyForcibly();
                    throw new IOException("Command timed out after " + timeoutMs + " ms");
                }
                return p.exitValue();
            } else {
                return p.waitFor();
            }
        } finally {
            if (executorService != null) {
                Thread.sleep(ON_CLOSE_WAIT_MILLIS); // Give some time for gobbler to transmit text
                p.getInputStream().close();
                executorService.shutdown();
            }
        }
    }

    public static String[] getCmd(String command) {
        if (SystemUtils.IS_OS_WINDOWS) {
            return new String[] {"cmd.exe", "/c", command};
        } else {
            return new String[] {"/bin/sh", "-c", command};
        }
    }

    private static class StreamGobbler implements Runnable {
        private final InputStream inputStream;
        private final Consumer<String> consumer;

        StreamGobbler(InputStream inputStream, Consumer<String> consumer) {
            this.inputStream = inputStream;
            this.consumer = consumer;
        }

        @Override
        public void run() {
            new BufferedReader(new InputStreamReader(inputStream)).lines().forEach(consumer);
        }
    }
}
