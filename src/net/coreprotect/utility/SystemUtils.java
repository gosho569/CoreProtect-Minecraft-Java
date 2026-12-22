package net.coreprotect.utility;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;

public class SystemUtils {
    private static final Pattern GHZ_PATTERN = Pattern.compile("(\\d+\\.\\d+)GHz");
    private static volatile boolean testMode = Boolean.getBoolean("net.coreprotect.test");
    private static volatile String processorInfo = null;
    private static volatile boolean log4jInitialized = false;
    private static volatile Double appleProcessorSpeed = null;

    private SystemUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static void setTestMode(boolean enabled) {
        testMode = enabled;
        if (enabled) {
            processorInfo = "Test Processor";
        }
    }

    public static boolean isAppleSilicon() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String osArch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return osName.contains("mac") && (osArch.contains("aarch64") || osArch.contains("arm"));
    }

    public static Double getAppleSiliconSpeed() {
        if (appleProcessorSpeed != null) {
            return appleProcessorSpeed;
        }

        if (testMode) {
            return 3.2;
        }

        String modelName = getProcessorModel();
        if (modelName == null) {
            return 3.2;
        }

        Double resolved = resolveAppleSiliconSpeed(modelName);
        appleProcessorSpeed = resolved;
        return resolved;
    }

    public static Double resolveAppleSiliconSpeed(String modelName) {
        if (modelName == null) {
            return 3.2;
        }

        if (modelName.contains("GHz")) {
            try {
                Matcher matcher = GHZ_PATTERN.matcher(modelName);
                if (matcher.find()) {
                    return Double.parseDouble(matcher.group(1));
                }
            } catch (Exception var2) {
            }
        }

        if (modelName.contains("M5")) {
            return getMSeriesSpeed("M5", modelName);
        } else if (modelName.contains("M4")) {
            return getMSeriesSpeed("M4", modelName);
        } else if (modelName.contains("M3")) {
            return getMSeriesSpeed("M3", modelName);
        } else if (modelName.contains("M2")) {
            return getMSeriesSpeed("M2", modelName);
        } else {
            return modelName.contains("M1") ? getMSeriesSpeed("M1", modelName) : 3.0;
        }
    }

    private static Double getMSeriesSpeed(String series, String chipInfo) {
        switch (series) {
            case "M1":
                if (!chipInfo.contains("Pro") && !chipInfo.contains("Max") && !chipInfo.contains("Ultra")) {
                    return 3.2;
                }

                return 3.23;
            case "M2":
                if (!chipInfo.contains("Pro") && !chipInfo.contains("Max") && !chipInfo.contains("Ultra")) {
                    return 3.5;
                }

                return 3.7;
            case "M3":
                if (!chipInfo.contains("Pro") && !chipInfo.contains("Max")) {
                    return 4.0;
                }

                return 4.05;
            case "M4":
                if (!chipInfo.contains("Max") && !chipInfo.contains("Pro")) {
                    return 4.3;
                }

                return 4.5;
            case "M5":
                if (!chipInfo.contains("Max") && !chipInfo.contains("Pro") && !chipInfo.contains("Ultra")) {
                    return 4.5;
                }

                return 4.6;
            default:
                return 3.2;
        }
    }

    private static String getProcessorModel() {
        Process process = null;

        try {
            ProcessBuilder pb = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string");
            process = pb.start();
            if (process.waitFor(500L, TimeUnit.MILLISECONDS)) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    return reader.readLine();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception var14) {
        } finally {
            if (process != null) {
                process.destroyForcibly();
            }
        }

        return null;
    }

    public static boolean requiresWin32ExceptionCheck() {
        String osName = System.getProperty("os.name", "");
        String archDataModel = System.getProperty("sun.arch.data.model", "");
        return osName.startsWith("Windows") && !archDataModel.equals("64");
    }

    public static SystemUtils.ProcessorInfo getProcessorInfo() {
        if (!testMode && !isLog4jDisabled()) {
            try {
                Class.forName("com.sun.jna.Platform");
                String osName = System.getProperty("os.name", "");
                String javaRuntimeName = System.getProperty("java.runtime.name", "");
                if (requiresWin32ExceptionCheck()) {
                    Class.forName("com.sun.jna.platform.win32.Win32Exception");
                } else if (osName.toLowerCase(Locale.ROOT).contains("android") || javaRuntimeName.toLowerCase(Locale.ROOT).contains("android")) {
                    return null;
                }

                try {
                    if (!log4jInitialized) {
                        Configurator.setLevel("oshi.hardware.common.AbstractCentralProcessor", Level.OFF);
                        log4jInitialized = true;
                    }
                } catch (Exception var9) {
                }

                Class<?> systemInfoClass = Class.forName("oshi.SystemInfo");
                Object systemInfo = systemInfoClass.getDeclaredConstructor().newInstance();
                Object hardware = systemInfoClass.getMethod("getHardware").invoke(systemInfo);
                Object processor = Class.forName("oshi.hardware.HardwareAbstractionLayer").getMethod("getProcessor").invoke(hardware);
                Object identifier = Class.forName("oshi.hardware.CentralProcessor").getMethod("getProcessorIdentifier").invoke(processor);
                String name = String.valueOf(identifier.getClass().getMethod("getName").invoke(identifier));
                Object maxFrequency = Class.forName("oshi.hardware.CentralProcessor").getMethod("getMaxFreq").invoke(processor);
                return new SystemUtils.ProcessorInfo(name, ((Number)maxFrequency).longValue());
            } catch (LinkageError | ReflectiveOperationException | RuntimeException var10) {
                return null;
            }
        } else {
            return null;
        }
    }

    public static String getProcessorInfoString() {
        if (processorInfo != null) {
            return processorInfo;
        } else {
            SystemUtils.ProcessorInfo processor = getProcessorInfo();
            if (processor != null) {
                processorInfo = processor.getName();
                return processorInfo;
            } else {
                return "Unknown";
            }
        }
    }

    private static boolean isLog4jDisabled() {
        return Boolean.getBoolean("log4j2.disable")
            || Boolean.getBoolean("net.coreprotect.disable.log4j")
            || System.getProperty("log4j.configurationFile", "").contains("no-log4j2.xml");
    }

    public static final class ProcessorInfo {
        private final String name;
        private final long maxFrequency;

        private ProcessorInfo(String name, long maxFrequency) {
            this.name = name;
            this.maxFrequency = maxFrequency;
        }

        public String getName() {
            return this.name;
        }

        public long getMaxFrequency() {
            return this.maxFrequency;
        }
    }
}
