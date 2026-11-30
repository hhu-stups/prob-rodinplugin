/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.chart;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** numbers for the History Chart: ProB's values, axis ticks and labels */
final class ChartNumbers {

	private ChartNumbers() {
	}

	/** @return the number ProB printed, or NaN */
	static double parse(final String text) {
		final String t = text.replace('−', '-').replace(" ", "");
		if (t.isEmpty() || !(Character.isDigit(t.charAt(0)) || t.charAt(0) == '-'
				|| t.charAt(0) == '.'))
			return Double.NaN;
		try {
			return Double.parseDouble(t);
		} catch (NumberFormatException e) {
			return Double.NaN;
		}
	}

	/** @return about count "nice" values between min and max */
	static double[] ticks(final double min, final double max, final int count,
			final boolean integers) {
		final double range = max - min;
		if (!(range > 0) || Double.isInfinite(range))
			return new double[] { min };
		double step = Math.pow(10, Math.floor(Math.log10(range / count)));
		final double rest = range / count / step;
		if (rest > 5)
			step *= 10;
		else if (rest > 2)
			step *= 5;
		else if (rest > 1)
			step *= 2;
		if (integers && step < 1)
			step = 1;
		final List<Double> result = new ArrayList<Double>();
		for (double t = Math.ceil(min / step) * step; t <= max + step * 1e-9
				&& result.size() < 1000; t += step)
			result.add(Math.abs(t) < step * 1e-9 ? 0 : t);
		final double[] array = new double[result.size()];
		for (int i = 0; i < array.length; i++)
			array[i] = result.get(i);
		return array;
	}

	/** formats a number with as many decimals as the ticks need */
	static String number(final double v, final double[] ticks) {
		if (v == Math.rint(v) && Math.abs(v) < 1e15
				&& (ticks == null || ticks.length < 2 || ticks[1] - ticks[0] >= 1))
			return String.valueOf((long) v);
		if (ticks == null || ticks.length < 2) {
			final String s = String.format(Locale.ROOT, "%.6g", v);
			return s.contains("e") ? s.replaceFirst("\\.?0+e", "e") : s
					.replaceFirst("\\.?0+$", "");
		}
		final double step = ticks[1] - ticks[0];
		final int decimals = Math.max(0,
				Math.min(10, (int) -Math.floor(Math.log10(step))));
		return String.format(Locale.ROOT, "%." + decimals + "f", v);
	}

	static String shorten(final String text, final int max) {
		final String one = text.replace('\n', ' ');
		return one.length() <= max ? one : one.substring(0, max - 1) + "…";
	}

	/**
	 * @return the distinct texts, sorted with the numbers in them compared as
	 *         numbers, e.g. S1, S2, S10
	 */
	static List<String> naturallySorted(final Collection<String> texts) {
		final List<String> sorted = new ArrayList<String>(
				new LinkedHashSet<String>(texts));
		Collections.sort(sorted, ChartNumbers::compareNaturally);
		return sorted;
	}

	private static int compareNaturally(final String a, final String b) {
		int i = 0, j = 0;
		while (i < a.length() && j < b.length()) {
			final char ca = a.charAt(i), cb = b.charAt(j);
			if (Character.isDigit(ca) && Character.isDigit(cb)) {
				final int si = i, sj = j;
				while (i < a.length() && Character.isDigit(a.charAt(i)))
					i++;
				while (j < b.length() && Character.isDigit(b.charAt(j)))
					j++;
				final String na = a.substring(si, i).replaceFirst("^0+(?=.)", "");
				final String nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
				final int c = na.length() != nb.length() ? na.length()
						- nb.length() : na.compareTo(nb);
				if (c != 0)
					return c;
			} else {
				if (ca != cb)
					return ca - cb;
				i++;
				j++;
			}
		}
		final int c = (a.length() - i) - (b.length() - j);
		return c != 0 ? c : a.compareTo(b);
	}
}
