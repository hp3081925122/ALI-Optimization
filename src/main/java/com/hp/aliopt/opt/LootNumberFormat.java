package com.hp.aliopt.opt;

import com.hp.aliopt.AliGeneration;

import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** 每个线程只保存当前语言的一个格式化器，按前置版本保留小概率的显示精度。 */
public final class LootNumberFormat {
    private static final ThreadLocal<Holder> CACHE = new ThreadLocal<>();

    private LootNumberFormat() {
    }

    public static String format(double value, Locale locale, boolean cache) {
        if (Double.isInfinite(value)) {
            return value > 0.0 ? "\u221e" : "\u2212\u221e";
        }
        Holder holder = cache ? CACHE.get() : null;
        if (holder == null || !holder.locale.equals(locale)) {
            DecimalFormat format = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale));
            format.setRoundingMode(RoundingMode.HALF_UP);
            holder = new Holder(locale, format);
            if (cache) {
                CACHE.set(holder);
            }
        }
        DecimalFormat format = holder.format;
        if (AliGeneration.VARIABLE_PRECISION) {
            double magnitude = Math.abs(value);
            int decimals = magnitude > 0.0 && magnitude < 0.1
                    ? 1 - (int) Math.floor(Math.log10(magnitude)) : 2;
            if (format.getMaximumFractionDigits() != decimals) {
                format.setMaximumFractionDigits(decimals);
            }
        }
        String text = format.format(value);
        if (text.equals("-0")) {
            return "0";
        }
        return text.startsWith("-") ? "\u2212" + text.substring(1) : text;
    }

    private record Holder(Locale locale, DecimalFormat format) {
    }
}
