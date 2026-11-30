/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.chart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntConsumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;

/**
 * Draws numerical series over the steps of the animation history: as one
 * chart, or as one chart per series stacked on top of each other, with the
 * history step (or the values of another expression) on the x axis. The
 * steps after the current one (after going back in the history) are drawn
 * dotted; the current step is marked. The mouse shows the values of a step,
 * a click goes to it, the wheel zooms the x axis, dragging moves it and a
 * double-click shows everything again.
 */
final class ChartCanvas extends Canvas {

	/** a numerical series: NaN where there is no numerical value */
	static final class Series {
		final String label;
		final int colour;
		final double[] values;
		/** the values as ProB printed them, for the tooltip; null: none */
		final String[] texts;
		/**
		 * the names of the values 0, 1, ... if all values are of a
		 * finite set, e.g. FALSE and TRUE for a boolean or the elements of an
		 * enumerated set; null for numbers
		 */
		final List<String> categories;

		Series(final String label, final int colour, final double[] values,
				final String[] texts, final List<String> categories) {
			this.label = label;
			this.colour = colour;
			this.values = values;
			this.texts = texts;
			this.categories = categories;
		}
	}

	/** what is drawn */
	static final class Data {
		final int steps;
		final int current;
		/** the event that led to each step ("" for the first) */
		final String[] events;
		final List<Series> series;
		/** the x values, or null for the history step */
		final Series x;

		Data(final int steps, final int current, final String[] events,
				final List<Series> series, final Series x) {
			this.steps = steps;
			this.current = current;
			this.events = events;
			this.series = series;
			this.x = x;
		}
	}

	private static final RGB[] LIGHT = { new RGB(31, 119, 180),
			new RGB(255, 127, 14), new RGB(44, 160, 44), new RGB(214, 39, 40),
			new RGB(148, 103, 189), new RGB(140, 86, 75),
			new RGB(227, 119, 194), new RGB(23, 190, 207) };
	private static final RGB[] DARK = { new RGB(100, 170, 240),
			new RGB(255, 160, 80), new RGB(110, 210, 110),
			new RGB(255, 110, 110), new RGB(190, 150, 240),
			new RGB(200, 150, 130), new RGB(245, 150, 215),
			new RGB(80, 220, 235) };

	static final int COLOURS = LIGHT.length;

	private final Color[] colours = new Color[COLOURS];
	private Color grid;
	private Color background;
	private Color foreground;

	private Data data;
	private String message = "";
	private boolean stepLines = true;
	private boolean separate;

	/** the shown range of the x axis; null: everything */
	private double[] view;
	private int hover = -1;
	private Point dragStart;
	private double[] dragView;
	private boolean dragged;
	private IntConsumer stepListener = i -> {
	};

	// the layout of the last painting, for the mouse
	private Rectangle plot = new Rectangle(0, 0, 0, 0);
	private double xMin, xMax;
	private final List<double[]> panelRanges = new ArrayList<double[]>();
	private final List<Rectangle> panels = new ArrayList<Rectangle>();

	ChartCanvas(final Composite parent) {
		super(parent, SWT.DOUBLE_BUFFERED);
		createColours();
		addPaintListener(e -> {
			final Rectangle area = getClientArea();
			paint(e.gc, area.width, area.height, true);
		});
		addListener(SWT.Dispose, e -> disposeColours());
		addListener(SWT.MouseMove, e -> mouseMoved(e.x, e.y));
		addListener(SWT.MouseExit, e -> {
			if (dragStart == null)
				setHover(-1);
		});
		addListener(SWT.MouseDown, e -> {
			if (e.button == 1) {
				dragStart = new Point(e.x, e.y);
				dragView = view == null ? null : view.clone();
				dragged = false;
			}
		});
		addListener(SWT.MouseUp, e -> {
			if (e.button != 1 || dragStart == null)
				return;
			dragStart = null;
			if (!dragged && hover >= 0 && e.count == 1)
				stepListener.accept(hover);
		});
		addListener(SWT.MouseDoubleClick, e -> {
			view = null;
			redraw();
		});
		addListener(SWT.MouseVerticalWheel, e -> zoom(e.x, e.count));
		getDisplay().addListener(SWT.Settings, settingsListener);
		addListener(SWT.Dispose,
				e -> getDisplay().removeListener(SWT.Settings, settingsListener));
	}

	/** the theme changed, e.g. to dark */
	private final org.eclipse.swt.widgets.Listener settingsListener = e -> {
		if (isDisposed())
			return;
		disposeColours();
		createColours();
		redraw();
	};

	private void createColours() {
		final Display display = getDisplay();
		background = display.getSystemColor(SWT.COLOR_LIST_BACKGROUND);
		foreground = display.getSystemColor(SWT.COLOR_LIST_FOREGROUND);
		final RGB bg = background.getRGB();
		final boolean dark = (bg.red * 299 + bg.green * 587 + bg.blue * 114) / 1000 < 128;
		for (int i = 0; i < COLOURS; i++)
			colours[i] = new Color(display, dark ? DARK[i] : LIGHT[i]);
		final RGB fg = foreground.getRGB();
		grid = new Color(display, mix(bg, fg, 0.15));
	}

	private static RGB mix(final RGB a, final RGB b, final double share) {
		return new RGB((int) (a.red + (b.red - a.red) * share),
				(int) (a.green + (b.green - a.green) * share),
				(int) (a.blue + (b.blue - a.blue) * share));
	}

	private void disposeColours() {
		for (int i = 0; i < COLOURS; i++)
			if (colours[i] != null)
				colours[i].dispose();
		if (grid != null)
			grid.dispose();
	}

	/** @return the colour of a series, also for the list of series */
	Color colour(final int index) {
		return colours[index % COLOURS];
	}

	void setStepListener(final IntConsumer listener) {
		this.stepListener = listener;
	}

	/** shows the data; with a message (e.g. why there is nothing) */
	void showData(final Data data, final String message) {
		// the zoom is kept while the x axis stays the history step (e.g. after
		// a step); it is reset if the axis changes
		final boolean sameAxis = this.data != null && data != null
				&& (this.data.x == null ? data.x == null : data.x != null
						&& this.data.x.label.equals(data.x.label));
		this.data = data;
		this.message = message == null ? "" : message;
		if (!sameAxis)
			view = null;
		hover = -1;
		redraw();
	}

	void setStepLines(final boolean stepLines) {
		this.stepLines = stepLines;
		redraw();
	}

	void setSeparate(final boolean separate) {
		this.separate = separate;
		redraw();
	}

	// ------------------------------------------------------------ painting

	/**
	 * paints the chart
	 *
	 * @param interactive
	 *            whether to draw the mouse's step (not for saving as image)
	 */
	void paint(final GC gc, final int width, final int height,
			final boolean interactive) {
		gc.setAntialias(SWT.ON);
		gc.setTextAntialias(SWT.ON);
		gc.setBackground(background);
		gc.setForeground(foreground);
		gc.setFont(getFont());
		gc.fillRectangle(0, 0, width, height);
		panels.clear();
		panelRanges.clear();
		final List<Series> shown = data == null ? new ArrayList<Series>()
				: data.series;
		if (data == null || data.steps == 0 || shown.isEmpty()) {
			drawMessage(gc, width, height, message.isEmpty() ? "Nothing to show."
					: message);
			return;
		}
		final int lineHeight = gc.getFontMetrics().getHeight();

		// the x axis
		final double[] fullX = fullXRange();
		if (view == null) {
			xMin = fullX[0];
			xMax = fullX[1];
		} else {
			xMin = view[0];
			xMax = view[1];
		}
		if (xMax <= xMin)
			xMax = xMin + 1;

		// the y axes: one range per panel
		final List<List<Series>> panelSeries = new ArrayList<List<Series>>();
		if (separate)
			for (Series s : shown) {
				final List<Series> one = new ArrayList<Series>();
				one.add(s);
				panelSeries.add(one);
			}
		else
			panelSeries.add(shown);
		int labelWidth = 0;
		final List<double[]> ticksPerPanel = new ArrayList<double[]>();
		for (List<Series> group : panelSeries) {
			final double[] range = yRange(group);
			panelRanges.add(range);
			final List<String> categories = categories(group);
			final double[] ticks = categories != null
					&& categories.size() <= MAX_CATEGORY_TICKS ? categoryTicks(categories
					.size()) : ChartNumbers.ticks(range[0], range[1],
					separate && panelSeries.size() > 1 ? 3 : 6,
					integral(group));
			ticksPerPanel.add(ticks);
			for (double t : ticks)
				labelWidth = Math.max(labelWidth,
						gc.textExtent(yLabel(group, t, ticks)).x);
		}

		// the legend, above the chart (one chart) or in each panel
		int top = 6;
		if (!separate)
			top = drawLegend(gc, shown, 8, 4, width - 16) + 6;
		final int left = labelWidth + 12;
		final int bottom = height - lineHeight * 2 - 6;
		final int right = width - 14;
		plot = new Rectangle(left, top, Math.max(1, right - left), Math.max(1,
				bottom - top));
		if (plot.width < 20 || plot.height < 20) {
			drawMessage(gc, width, height, "The view is too small.");
			return;
		}
		final int gap = separate ? 8 : 0;
		final int n = panelSeries.size();
		final int panelHeight = (plot.height - gap * (n - 1)) / n;

		final double[] xTicks = ChartNumbers.ticks(xMin, xMax,
				Math.max(2, plot.width / 70), data.x == null
						|| integral(Collections.singletonList(data.x)));
		for (int p = 0; p < n; p++) {
			final Rectangle panel = new Rectangle(plot.x, plot.y + p
					* (panelHeight + gap), plot.width, panelHeight);
			panels.add(panel);
			drawPanel(gc, panel, panelSeries.get(p), panelRanges.get(p),
					ticksPerPanel.get(p), xTicks, interactive);
		}
		// the x axis' labels
		gc.setForeground(foreground);
		for (double t : xTicks) {
			final int px = toX(t);
			final String text = data.x == null ? ChartNumbers.number(t,
					xTicks) : yLabel(Collections.singletonList(data.x), t, xTicks);
			final int w = gc.textExtent(text).x;
			gc.drawText(text, px - w / 2, plot.y + plot.height + 3, true);
		}
		final String axis = data.x == null ? "history step" : data.x.label;
		final int w = gc.textExtent(axis).x;
		gc.drawText(axis, plot.x + (plot.width - w) / 2, plot.y + plot.height
				+ 3 + lineHeight, true);
		if (interactive && hover >= 0)
			drawTooltip(gc, width, height);
	}

	private void drawMessage(final GC gc, final int width, final int height,
			final String text) {
		gc.setForeground(foreground);
		final Point size = gc.textExtent(text, SWT.DRAW_DELIMITER);
		gc.drawText(text, Math.max(4, (width - size.x) / 2), Math.max(4,
				(height - size.y) / 2), SWT.DRAW_DELIMITER
				| SWT.DRAW_TRANSPARENT);
	}

	/** @return the bottom of the legend */
	private int drawLegend(final GC gc, final List<Series> shown, final int x0,
			final int y0, final int width) {
		final int lineHeight = gc.getFontMetrics().getHeight();
		int x = x0;
		int y = y0;
		for (Series s : shown) {
			final String text = ChartNumbers.shorten(s.label, 40);
			final int w = 22 + gc.textExtent(text).x + 14;
			if (x > x0 && x + w > x0 + width) {
				x = x0;
				y += lineHeight + 2;
			}
			gc.setForeground(colour(s.colour));
			gc.setLineWidth(2);
			gc.drawLine(x, y + lineHeight / 2, x + 16, y + lineHeight / 2);
			gc.setLineWidth(1);
			gc.setForeground(foreground);
			gc.drawText(text, x + 22, y, true);
			x += w;
		}
		return y + lineHeight;
	}

	private void drawPanel(final GC gc, final Rectangle panel,
			final List<Series> group, final double[] range,
			final double[] yTicks, final double[] xTicks,
			final boolean interactive) {
		final int lineHeight = gc.getFontMetrics().getHeight();
		// the grid and the y axis' labels
		gc.setLineWidth(1);
		gc.setLineStyle(SWT.LINE_SOLID);
		for (double t : yTicks) {
			final int py = toY(t, panel, range);
			gc.setForeground(grid);
			gc.drawLine(panel.x, py, panel.x + panel.width, py);
			gc.setForeground(foreground);
			final String text = yLabel(group, t, yTicks);
			gc.drawText(text, panel.x - 6 - gc.textExtent(text).x, py
					- lineHeight / 2, true);
		}
		gc.setForeground(grid);
		for (double t : xTicks) {
			final int px = toX(t);
			gc.drawLine(px, panel.y, px, panel.y + panel.height);
		}
		gc.setForeground(foreground);
		gc.drawRectangle(panel.x, panel.y, panel.width, panel.height);
		if (separate) {
			// the series' name in its colour
			final Series s = group.get(0);
			gc.setForeground(colour(s.colour));
			gc.drawText(ChartNumbers.shorten(s.label, 60), panel.x + 6, panel.y + 2, true);
		}

		final Rectangle clip = new Rectangle(panel.x + 1, panel.y + 1,
				panel.width - 1, panel.height - 1);
		gc.setClipping(clip);
		// the current step
		if (data.x == null && data.current >= 0) {
			final int px = toX(data.current);
			gc.setForeground(foreground);
			gc.setLineStyle(SWT.LINE_DASH);
			gc.drawLine(px, panel.y, px, panel.y + panel.height);
			gc.setLineStyle(SWT.LINE_SOLID);
		}
		if (interactive && hover >= 0 && data.x == null) {
			gc.setForeground(grid);
			gc.setLineWidth(3);
			final int px = toX(hover);
			gc.drawLine(px, panel.y, px, panel.y + panel.height);
			gc.setLineWidth(1);
		}
		for (Series s : group)
			drawSeries(gc, s, panel, range, interactive);
		gc.setClipping((Rectangle) null);
	}

	private void drawSeries(final GC gc, final Series s, final Rectangle panel,
			final double[] range, final boolean interactive) {
		final Color colour = colour(s.colour);
		gc.setForeground(colour);
		gc.setBackground(colour);
		gc.setLineWidth(2);
		final double[] y = s.values;
		final int steps = Math.min(data.steps, y.length);
		final boolean markers = data.x != null
				|| plot.width / Math.max(1.0, xMax - xMin) >= 7;
		int lastX = 0, lastY = 0;
		boolean hasLast = false;
		for (int i = 0; i < steps; i++) {
			final double xv = xValue(i);
			if (Double.isNaN(y[i]) || Double.isNaN(xv)) {
				hasLast = false;
				continue;
			}
			final int px = toX(xv);
			final int py = toY(y[i], panel, range);
			if (hasLast) {
				// the steps after the current one are dotted
				gc.setLineStyle(i > data.current ? SWT.LINE_DOT
						: SWT.LINE_SOLID);
				if (stepLines && data.x == null) {
					gc.drawLine(lastX, lastY, px, lastY);
					gc.drawLine(px, lastY, px, py);
				} else
					gc.drawLine(lastX, lastY, px, py);
				gc.setLineStyle(SWT.LINE_SOLID);
			}
			if (markers || i == data.current || i == hover && interactive
					|| !hasLast && (i + 1 >= steps || Double.isNaN(y[i + 1])))
				marker(gc, px, py, i, interactive);
			lastX = px;
			lastY = py;
			hasLast = true;
		}
		gc.setLineWidth(1);
	}

	private void marker(final GC gc, final int px, final int py,
			final int step, final boolean interactive) {
		if (step == data.current || interactive && step == hover) {
			gc.setLineWidth(2);
			gc.drawOval(px - 5, py - 5, 10, 10);
			gc.fillOval(px - 2, py - 2, 5, 5);
		} else if (step > data.current) {
			gc.setLineWidth(1);
			gc.drawOval(px - 3, py - 3, 6, 6);
		} else
			gc.fillOval(px - 3, py - 3, 6, 6);
		gc.setLineWidth(2);
	}

	private void drawTooltip(final GC gc, final int width, final int height) {
		final List<String> lines = new ArrayList<String>();
		final List<Color> lineColours = new ArrayList<Color>();
		final String event = hover < data.events.length ? data.events[hover]
				: "";
		lines.add("Step " + hover
				+ (hover == data.current ? " (current)" : hover > data.current ? " (after the current step)" : "")
				+ (event.isEmpty() ? "" : ", after " + ChartNumbers.shorten(event, 60)));
		lineColours.add(null);
		if (data.x != null) {
			lines.add(ChartNumbers.shorten(data.x.label, 40) + " = " + text(data.x, hover));
			lineColours.add(null);
		}
		for (Series s : data.series) {
			lines.add(ChartNumbers.shorten(s.label, 40) + " = " + text(s, hover));
			lineColours.add(colour(s.colour));
		}
		lines.add(hover == data.current ? "" : "Click: go to this step");
		lineColours.add(null);
		final Display display = getDisplay();
		final int lineHeight = gc.getFontMetrics().getHeight();
		int w = 0;
		for (String line : lines)
			w = Math.max(w, gc.textExtent(line).x);
		w += 16 + 12;
		final int h = lines.size() * lineHeight + 8;
		int x = hoverX() + 14;
		if (x + w > width - 2)
			x = Math.max(2, hoverX() - 14 - w);
		int y = plot.y + 6;
		if (y + h > height - 2)
			y = Math.max(2, height - 2 - h);
		gc.setBackground(display.getSystemColor(SWT.COLOR_INFO_BACKGROUND));
		gc.setForeground(display.getSystemColor(SWT.COLOR_INFO_FOREGROUND));
		gc.fillRectangle(x, y, w, h);
		gc.drawRectangle(x, y, w, h);
		for (int i = 0; i < lines.size(); i++) {
			final int ly = y + 4 + i * lineHeight;
			if (lineColours.get(i) != null) {
				gc.setBackground(lineColours.get(i));
				gc.fillRectangle(x + 6, ly + lineHeight / 2 - 4, 9, 9);
			}
			gc.setForeground(display.getSystemColor(SWT.COLOR_INFO_FOREGROUND));
			gc.drawText(lines.get(i), x + 6
					+ (lineColours.get(i) != null ? 14 : 0), ly, true);
		}
	}

	private static String text(final Series s, final int step) {
		if (s.texts != null && step < s.texts.length && s.texts[step] != null)
			return ChartNumbers.shorten(s.texts[step], 60);
		return step < s.values.length && !Double.isNaN(s.values[step]) ? ChartNumbers.number(
				s.values[step], null) : "no value";
	}

	// ------------------------------------------------------------ geometry

	private double xValue(final int step) {
		if (data.x == null)
			return step;
		return step < data.x.values.length ? data.x.values[step] : Double.NaN;
	}

	private double[] fullXRange() {
		if (data.x == null)
			return new double[] { 0, Math.max(1, data.steps - 1) };
		final double[] r = range(data.x.values);
		if (Double.isNaN(r[0]))
			return new double[] { 0, 1 };
		final double pad = (r[1] - r[0]) * 0.03;
		return r[1] > r[0] ? new double[] { r[0] - pad, r[1] + pad }
				: new double[] { r[0] - 1, r[0] + 1 };
	}

	private static double[] range(final double[] values) {
		double min = Double.NaN, max = Double.NaN;
		for (double v : values)
			if (!Double.isNaN(v) && !Double.isInfinite(v)) {
				if (Double.isNaN(min) || v < min)
					min = v;
				if (Double.isNaN(max) || v > max)
					max = v;
			}
		return new double[] { min, max };
	}

	private static double[] yRange(final List<Series> group) {
		final List<String> categories = categories(group);
		if (categories != null) {
			final double pad = Math.max(0.15, (categories.size() - 1) * 0.06);
			return new double[] { -pad, categories.size() - 1 + pad };
		}
		double min = Double.NaN, max = Double.NaN;
		for (Series s : group) {
			final double[] r = range(s.values);
			if (Double.isNaN(r[0]))
				continue;
			min = Double.isNaN(min) ? r[0] : Math.min(min, r[0]);
			max = Double.isNaN(max) ? r[1] : Math.max(max, r[1]);
		}
		if (Double.isNaN(min))
			return new double[] { 0, 1 };
		if (max - min < 1e-12) {
			final double d = Math.max(1, Math.abs(min) * 0.1);
			return new double[] { min - d, max + d };
		}
		final double pad = (max - min) * 0.06;
		return new double[] { min - pad, max + pad };
	}

	/**
	 * whether all values are integers (or booleans): then the axis has no
	 * ticks between integers, e.g. no 0.5
	 */
	private static boolean integral(final List<Series> group) {
		for (Series s : group)
			for (double v : s.values)
				if (!Double.isNaN(v) && v != Math.rint(v))
					return false;
		return true;
	}

	/** more categories get numerical ticks (each labelled with its name) */
	private static final int MAX_CATEGORY_TICKS = 12;

	/**
	 * @return the categories of the series, if they all have the same ones
	 *         (e.g. all are booleans); else null: then they are drawn as the
	 *         numbers 0, 1, ...
	 */
	static List<String> categories(final List<Series> group) {
		if (group.isEmpty())
			return null;
		final List<String> categories = group.get(0).categories;
		for (Series s : group)
			if (s.categories == null || !s.categories.equals(categories))
				return null;
		return categories;
	}

	private static double[] categoryTicks(final int n) {
		final double[] ticks = new double[n];
		for (int i = 0; i < n; i++)
			ticks[i] = i;
		return ticks;
	}

	private int toX(final double x) {
		return plot.x + (int) Math.round((x - xMin) / (xMax - xMin)
				* plot.width);
	}

	private double fromX(final int px) {
		return xMin + (px - plot.x) * (xMax - xMin) / plot.width;
	}

	private static int toY(final double y, final Rectangle panel,
			final double[] range) {
		return panel.y + panel.height
				- (int) Math.round((y - range[0]) / (range[1] - range[0])
						* panel.height);
	}

	private int hoverX() {
		if (hover < 0)
			return 0;
		final double xv = xValue(hover);
		return Double.isNaN(xv) ? plot.x : toX(xv);
	}

	// ------------------------------------------------------------ ticks

	private static String yLabel(final List<Series> group, final double t,
			final double[] ticks) {
		final List<String> categories = categories(group);
		if (categories != null) {
			final long i = Math.round(t);
			return i == t && i >= 0 && i < categories.size() ? ChartNumbers
					.shorten(categories.get((int) i), 20) : "";
		}
		return ChartNumbers.number(t, ticks);
	}

	// ------------------------------------------------------------ mouse

	private void mouseMoved(final int x, final int y) {
		if (data == null || data.steps == 0 || data.series.isEmpty()
				|| plot.width < 2)
			return;
		if (dragStart != null) {
			if (Math.abs(x - dragStart.x) > 3)
				dragged = true;
			if (dragged) {
				final double[] base = dragView != null ? dragView : new double[] {
						xMin, xMax };
				final double shift = (dragStart.x - x) * (base[1] - base[0])
						/ plot.width;
				view = new double[] { base[0] + shift, base[1] + shift };
				redraw();
			}
			return;
		}
		if (x < plot.x - 10 || x > plot.x + plot.width + 10 || y < plot.y
				|| y > plot.y + plot.height) {
			setHover(-1);
			return;
		}
		setHover(nearestStep(x, y));
	}

	private int nearestStep(final int x, final int y) {
		if (data.x == null) {
			final int step = (int) Math.round(fromX(x));
			return Math.max(0, Math.min(data.steps - 1, step));
		}
		// the point nearest to the mouse
		int best = -1;
		double bestDistance = Double.MAX_VALUE;
		for (int p = 0; p < panels.size(); p++) {
			final List<Series> group = separate ? data.series.subList(p, p + 1)
					: data.series;
			for (Series s : group)
				for (int i = 0; i < Math.min(data.steps, s.values.length); i++) {
					final double xv = xValue(i);
					if (Double.isNaN(xv) || Double.isNaN(s.values[i]))
						continue;
					final double dx = toX(xv) - x;
					final double dy = toY(s.values[i], panels.get(p),
							panelRanges.get(p)) - y;
					final double d = dx * dx + dy * dy;
					if (d < bestDistance) {
						bestDistance = d;
						best = i;
					}
				}
		}
		return bestDistance <= 30 * 30 ? best : -1;
	}

	private void setHover(final int step) {
		if (step != hover) {
			hover = step;
			setCursor(step >= 0 ? getDisplay().getSystemCursor(SWT.CURSOR_HAND)
					: null);
			redraw();
		}
	}

	private void zoom(final int x, final int count) {
		if (data == null || plot.width < 2 || count == 0)
			return;
		final double factor = count > 0 ? 0.8 : 1.25;
		final double centre = fromX(Math.max(plot.x, Math.min(plot.x
				+ plot.width, x)));
		double min = centre - (centre - xMin) * factor;
		double max = centre + (xMax - centre) * factor;
		final double[] full = fullXRange();
		if (max - min >= full[1] - full[0]) {
			view = null;
		} else {
			if (data.x == null && max - min < 2) {
				min = centre - 1;
				max = centre + 1;
			}
			view = new double[] { min, max };
		}
		redraw();
	}
}
