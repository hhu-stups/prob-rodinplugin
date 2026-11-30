/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.chart;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;
import org.eventb.core.IEventBRoot;

import de.prob.core.Animator;
import de.prob.core.IAnimationListener;
import de.prob.core.LanguageDependendAnimationPart;
import de.prob.core.ILifecycleListener;
import de.prob.core.command.CommandFormulas;
import de.prob.core.command.ComposedCommand;
import de.prob.core.command.EvaluateRawTermsCommand;
import de.prob.core.domainobjects.History;
import de.prob.core.domainobjects.HistoryItem;
import de.prob.core.domainobjects.Operation;
import de.prob.core.domainobjects.State;
import de.prob.core.langdep.EventBAnimatorPart;
import de.prob.exceptions.ProBException;
import de.prob.parserbase.ProBParseException;
import de.prob.prolog.term.PrologTerm;
import de.prob.ui.StaticListenerRegistry;
import de.prob.ui.console.ConsoleViewPart;
import de.prob.ui.graph.GraphViewPart;
import de.prob.ui.settings.ModelSettings;
import de.prob.ui.settings.SavedFormulasMenu;

/**
 * The ProB History Chart: numerical expressions (integers, reals, and
 * booleans as 0 and 1; predicates as bool(P); elements of an enumerated or
 * deferred set as 0, 1, ... in the set's order) evaluated in each state of the
 * animation history, drawn as a chart over the history steps, or over the
 * values of another expression (e.g. a time variable). The values of a state
 * never change, so they are kept: after a step only the new state is
 * evaluated. The formulas are those of the console (Rodin's parser and type
 * checker); they are remembered for the model.
 */
public class HistoryChartViewPart extends ViewPart implements
		ILifecycleListener, IAnimationListener {

	public static final String VIEW_ID = "de.prob.ui.HistoryChartView";

	/** the "command" of the saved formulas and the remembered series */
	private static final String COMMAND = "history_chart";
	private static final String SERIES_KEY = "history_chart_series";
	private static final String X_KEY = "history_chart_x";

	/** states evaluated with one call of probcli */
	private static final int BATCH = 100;

	/** the categories of a boolean: FALSE is drawn as 0, TRUE as 1 */
	private static final List<String> BOOLEANS = Arrays.asList("FALSE",
			"TRUE");

	/** in {@link #carriers}: the type of the formula is no carrier set */
	private static final List<String> NO_CARRIER = Collections
			.unmodifiableList(new ArrayList<String>());

	/** marks a value ProB could not compute */
	private static final String FAILED = "\u0000";

	/** a formula of the chart */
	private static final class Entry {
		final String formula;
		final int colour;
		boolean visible = true;

		Entry(final String formula, final int colour) {
			this.formula = formula;
			this.colour = colour;
		}
	}

	private final List<Entry> entries = new ArrayList<Entry>();
	private int nextColour;

	private Text field;
	private Text xField;
	private Label status;
	private Table list;
	private ChartCanvas chart;
	private Action stepLines;
	private Action separate;

	// the values of the formulas: formula -> state id -> value as printed
	private final Map<String, Map<String, String>> values = new ConcurrentHashMap<String, Map<String, String>>();
	private final Map<String, PrologTerm> parsed = new ConcurrentHashMap<String, PrologTerm>();
	private final Map<String, String> parseErrors = new ConcurrentHashMap<String, String>();
	/**
	 * the declared elements of the carrier set (enumerated or deferred set)
	 * that is the type of a formula, in their order (empty for a deferred
	 * set); {@link #NO_CARRIER} if its type is none
	 */
	private final Map<String, List<String>> carriers = new ConcurrentHashMap<String, List<String>>();
	/** why a formula has no numerical values, e.g. "{1,2}" is a set */
	private final Map<String, String> notNumeric = new HashMap<String, String>();

	/** what an evaluation found, merged in the UI thread */
	private static final class Result {
		final Map<String, Map<String, String>> values = new HashMap<String, Map<String, String>>();
		final Map<String, PrologTerm> parsed = new HashMap<String, PrologTerm>();
		final Map<String, String> parseErrors = new HashMap<String, String>();
		final Map<String, List<String>> carriers = new HashMap<String, List<String>>();
		String error;
	}

	private Job job;
	private boolean updateAgain;
	/** the model whose formulas are shown, to remember them */
	private IEventBRoot model;

	@Override
	public void createPartControl(final Composite parent) {
		de.prob.ui.DetachedViews.viewCreated(this);
		final GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		layout.verticalSpacing = 2;
		parent.setLayout(layout);
		createFields(parent);

		status = new Label(parent, SWT.WRAP);
		final GridData statusData = new GridData(SWT.FILL, SWT.TOP, true,
				false);
		statusData.horizontalIndent = 5;
		status.setLayoutData(statusData);

		final SashForm sash = new SashForm(parent, SWT.HORIZONTAL);
		sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		createList(sash);
		chart = new ChartCanvas(sash);
		chart.setStepListener(this::gotoStep);
		sash.setWeights(new int[] { 22, 78 });

		createActions();
		StaticListenerRegistry.registerListener((ILifecycleListener) this);
		StaticListenerRegistry.registerListener((IAnimationListener) this);
		modelChanged();
	}

	private void createFields(final Composite parent) {
		final Composite row = new Composite(parent, SWT.NONE);
		row.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		final GridLayout layout = new GridLayout(5, false);
		layout.marginHeight = 2;
		row.setLayout(layout);
		new Label(row, SWT.NONE).setText("Expression:");
		field = new Text(row, SWT.SINGLE | SWT.BORDER);
		field.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		field.setMessage("a number, e.g. card(active), or a predicate; Enter adds it");
		field.setToolTipText("An expression with a number (integer or real), a boolean, an element of an enumerated set or a predicate:"
				+ " Enter adds it to the chart.\nTab or Ctrl+Space: complete identifiers");
		field.addListener(SWT.DefaultSelection, e -> {
			final String text = field.getText().trim();
			if (!text.isEmpty()) {
				addFormula(text);
				// kept, e.g. to save it with the Saved menu
				field.selectAll();
			}
		});
		ConsoleViewPart.installMathSymbols(field);
		ConsoleViewPart.installCompletion(field);
		new SavedFormulasMenu(row, ModelSettings.Kind.CHART, field,
				new SavedFormulasMenu.Host() {
					@Override
					public String currentCommand() {
						return COMMAND;
					}

					@Override
					public String commandName(final String command) {
						return "History Chart";
					}

					@Override
					public void show(final String formula, final String command) {
						addFormula(formula);
					}

					@Override
					public void status(final String message) {
						setStatus(message, false);
					}
				});

		new Label(row, SWT.NONE).setText("X axis:");
		xField = new Text(row, SWT.SINGLE | SWT.BORDER);
		final GridData xData = new GridData(SWT.FILL, SWT.CENTER, false, false);
		xData.widthHint = 140;
		xField.setLayoutData(xData);
		xField.setMessage("history step");
		xField.setToolTipText("Empty: the history step. Or a numerical expression, e.g. a time variable:"
				+ " the formulas are drawn over its values (Enter applies it)");
		xField.addListener(SWT.DefaultSelection, e -> {
			remember();
			update();
		});
		ConsoleViewPart.installMathSymbols(xField);
		ConsoleViewPart.installCompletion(xField);
	}

	private void createList(final Composite parent) {
		list = new Table(parent, SWT.CHECK | SWT.MULTI | SWT.FULL_SELECTION
				| SWT.BORDER);
		list.setToolTipText("The formulas of the chart: uncheck one to hide it; Delete removes it");
		list.addListener(SWT.Selection, e -> {
			if (e.detail == SWT.CHECK) {
				final TableItem item = (TableItem) e.item;
				final Entry entry = (Entry) item.getData();
				entry.visible = item.getChecked();
				showChart();
			}
		});
		list.addListener(SWT.KeyDown, e -> {
			if (e.keyCode == SWT.DEL || e.keyCode == SWT.BS)
				removeSelected();
		});
		list.addListener(SWT.MouseDoubleClick, e -> {
			final TableItem[] selection = list.getSelection();
			if (selection.length == 1)
				field.setText(((Entry) selection[0].getData()).formula);
		});
		final Menu menu = new Menu(list);
		final MenuItem edit = new MenuItem(menu, SWT.PUSH);
		edit.setText("Copy to the Expression Field");
		edit.addListener(SWT.Selection, e -> {
			final TableItem[] selection = list.getSelection();
			if (selection.length > 0)
				field.setText(((Entry) selection[0].getData()).formula);
		});
		final MenuItem remove = new MenuItem(menu, SWT.PUSH);
		remove.setText("Remove");
		remove.addListener(SWT.Selection, e -> removeSelected());
		final MenuItem removeAll = new MenuItem(menu, SWT.PUSH);
		removeAll.setText("Remove All");
		removeAll.addListener(SWT.Selection, e -> {
			entries.clear();
			changed();
		});
		menu.addListener(SWT.Show, e -> {
			edit.setEnabled(list.getSelectionCount() > 0);
			remove.setEnabled(list.getSelectionCount() > 0);
			removeAll.setEnabled(!entries.isEmpty());
		});
		list.setMenu(menu);
		list.addListener(SWT.Dispose, e -> disposeImages());
	}

	private void createActions() {
		final IToolBarManager toolBar = getViewSite().getActionBars()
				.getToolBarManager();
		final ISharedImages images = PlatformUI.getWorkbench()
				.getSharedImages();
		stepLines = new Action("Steps", IAction.AS_CHECK_BOX) {
			@Override
			public void run() {
				chart.setStepLines(isChecked());
			}
		};
		stepLines.setToolTipText("Draw the values as steps (a value holds until the next event);"
				+ " otherwise connect them by straight lines");
		stepLines.setChecked(true);
		toolBar.add(stepLines);
		separate = new Action("Separate Charts", IAction.AS_CHECK_BOX) {
			@Override
			public void run() {
				chart.setSeparate(isChecked());
			}
		};
		separate.setToolTipText("One chart per formula, each with its own scale, on top of each other");
		toolBar.add(separate);
		toolBar.add(new Separator());
		final Action refresh = new Action("Refresh") {
			@Override
			public void run() {
				// e.g. after a parse error was fixed by changing the model
				values.clear();
				parsed.clear();
				parseErrors.clear();
				update();
			}
		};
		refresh.setToolTipText("Evaluate the formulas again in all states of the history");
		toolBar.add(refresh);
		toolBar.add(new Separator());
		final Action csv = new Action("Save Values As...") {
			@Override
			public void run() {
				saveCsv();
			}
		};
		csv.setToolTipText("Save the values in each step of the history as comma-separated values (.csv)");
		csv.setImageDescriptor(images
				.getImageDescriptor(ISharedImages.IMG_ETOOL_SAVE_EDIT));
		toolBar.add(csv);
		final Action png = new Action("Save Image As...") {
			@Override
			public void run() {
				savePng();
			}
		};
		png.setToolTipText("Save the chart as an image (.png)");
		toolBar.add(png);
	}

	// ------------------------------------------------------------ formulas

	/**
	 * adds a formula to the chart (if it is not there yet), e.g. for the
	 * console's :chart
	 */
	public void addFormula(final String formula) {
		final String text = formula.trim();
		if (text.isEmpty())
			return;
		for (Entry e : entries)
			if (e.formula.equals(text)) {
				e.visible = true;
				changed();
				return;
			}
		entries.add(new Entry(text, nextColour++));
		changed();
	}

	private void removeSelected() {
		for (TableItem item : list.getSelection())
			entries.remove(item.getData());
		changed();
	}

	/** the formulas changed: remembered, the list and the chart updated */
	private void changed() {
		remember();
		fillList();
		update();
	}

	/** remembers the formulas and the x axis for the model (in the workspace) */
	private void remember() {
		if (model == null)
			return;
		final StringBuilder text = new StringBuilder();
		for (Entry e : entries)
			text.append(e.formula.replace('\n', ' ')).append('\n');
		ModelSettings.setLastFormula(model, ModelSettings.Kind.CHART,
				SERIES_KEY, text.toString());
		ModelSettings.setLastFormula(model, ModelSettings.Kind.CHART, X_KEY,
				xField.getText().trim());
	}

	private final List<Image> images = new ArrayList<Image>();

	private void disposeImages() {
		for (Image image : images)
			image.dispose();
		images.clear();
	}

	private void fillList() {
		list.setRedraw(false);
		try {
			list.removeAll();
			disposeImages();
			for (Entry e : entries) {
				final TableItem item = new TableItem(list, SWT.NONE);
				item.setData(e);
				item.setChecked(e.visible);
				item.setImage(swatch(e.colour));
			}
			updateLabels();
		} finally {
			list.setRedraw(true);
		}
	}

	/** the formulas in the list, marked if they have errors */
	private void updateLabels() {
		for (TableItem item : list.getItems()) {
			final Entry e = (Entry) item.getData();
			String text = e.formula;
			final String error = parseErrors.get(e.formula);
			final String reason = notNumeric.get(e.formula);
			if (error != null)
				text += "  (error)";
			else if (reason != null)
				text += "  (not numerical)";
			if (!text.equals(item.getText()))
				item.setText(text);
			item.setForeground(error != null || reason != null ? list
					.getDisplay().getSystemColor(SWT.COLOR_RED) : null);
			item.setChecked(e.visible);
		}
	}

	private Image swatch(final int colour) {
		final Display display = list.getDisplay();
		final int size = 12;
		final Image image = new Image(display, size, size);
		final GC gc = new GC(image);
		gc.setBackground(list.getBackground());
		gc.fillRectangle(0, 0, size, size);
		gc.setBackground(chart.colour(colour));
		gc.fillRectangle(1, 1, size - 2, size - 2);
		gc.dispose();
		images.add(image);
		return image;
	}

	// ------------------------------------------------------------ model

	/** a new model, or none: its remembered formulas are shown */
	private void modelChanged() {
		cancelJob();
		values.clear();
		parsed.clear();
		parseErrors.clear();
		carriers.clear();
		notNumeric.clear();
		entries.clear();
		nextColour = 0;
		model = ModelSettings.animatedModel();
		xField.setText("");
		if (model != null) {
			final String series = ModelSettings.lastFormula(model,
					ModelSettings.Kind.CHART, SERIES_KEY);
			if (series != null)
				for (String formula : series.split("\n"))
					if (!formula.trim().isEmpty())
						entries.add(new Entry(formula.trim(), nextColour++));
			final String x = ModelSettings.lastFormula(model,
					ModelSettings.Kind.CHART, X_KEY);
			if (x != null)
				xField.setText(x);
		}
		fillList();
		update();
	}

	@Override
	public void reset() {
		asyncExec(this::modelChanged);
	}

	@Override
	public void currentStateChanged(final State currentState,
			final Operation operation) {
		asyncExec(this::update);
	}

	// ------------------------------------------------------------ evaluation

	/** the history: evaluates what is missing in the background, then shows it */
	private void update() {
		final Animator animator = Animator.getAnimator();
		final IEventBRoot animated = ModelSettings.animatedModel();
		if (animated != null && !animated.equals(model)) {
			// e.g. the reset came before the new model was loaded
			modelChanged();
			return;
		}
		if (!animator.isMachineLoaded()) {
			chart.showData(null, "No model is being animated.");
			setStatus("", false);
			return;
		}
		if (entries.isEmpty()) {
			chart.showData(null,
					"Enter a numerical expression above, e.g. card(active),\n"
							+ "to see its value in each step of the animation history.");
			setStatus("", false);
			return;
		}
		if (job != null) {
			// after the running evaluation
			updateAgain = true;
			return;
		}
		final List<String> formulas = formulas();
		final History history = animator.getHistory();
		final HistoryItem[] items = history.getAllItems();
		final Job evaluation = new Job("ProB History Chart") {
			@Override
			protected IStatus run(final IProgressMonitor monitor) {
				final Result result = evaluate(animator, formulas, items,
						monitor);
				final Job self = this;
				asyncExec(() -> {
					if (job != self)
						return; // e.g. another model: the results are old
					job = null;
					merge(result);
					if (updateAgain) {
						updateAgain = false;
						update();
						return;
					}
					showChart();
					if (result.error != null)
						setStatus(result.error, true);
				});
				return Status.OK_STATUS;
			}

			@Override
			protected void canceling() {
				Animator.getAnimator().sendUserInterruptSignal();
			}
		};
		evaluation.setSystem(true);
		job = evaluation;
		updateAgain = false;
		evaluation.schedule();
	}

	/** the formulas to evaluate: those of the chart and the x axis */
	private List<String> formulas() {
		final List<String> formulas = new ArrayList<String>();
		for (Entry e : entries)
			formulas.add(e.formula);
		final String x = xField.getText().trim();
		if (!x.isEmpty() && !formulas.contains(x))
			formulas.add(x);
		return formulas;
	}

	private void merge(final Result result) {
		parsed.putAll(result.parsed);
		parseErrors.putAll(result.parseErrors);
		carriers.putAll(result.carriers);
		for (Map.Entry<String, Map<String, String>> e : result.values
				.entrySet())
			values.computeIfAbsent(e.getKey(),
					k -> new ConcurrentHashMap<String, String>()).putAll(
					e.getValue());
	}

	/**
	 * evaluates the formulas in the initialised states of the history whose
	 * values are not known yet (in the background); the result is merged in
	 * the UI thread
	 */
	private Result evaluate(final Animator animator,
			final List<String> formulas, final HistoryItem[] items,
			final IProgressMonitor monitor) {
		final Result result = new Result();
		final Map<String, PrologTerm> terms = new HashMap<String, PrologTerm>(
				parsed);
		final List<String> ok = new ArrayList<String>();
		for (String formula : formulas) {
			if (!terms.containsKey(formula) && !parseErrors.containsKey(formula))
				parse(animator, formula, result);
			terms.putAll(result.parsed);
			if (terms.containsKey(formula))
				ok.add(formula);
		}
		findCarriers(animator, ok, result);
		// per state, the formulas whose value is missing
		final Map<String, List<String>> missing = new LinkedHashMap<String, List<String>>();
		for (HistoryItem item : items) {
			final State state = item.getState();
			if (state == null || !state.isInitialized())
				continue;
			for (String formula : ok) {
				final Map<String, String> known = values.get(formula);
				if (known == null || !known.containsKey(state.getId()))
					missing.computeIfAbsent(state.getId(),
							id -> new ArrayList<String>()).add(formula);
			}
		}
		final List<EvaluateRawTermsCommand> commands = new ArrayList<EvaluateRawTermsCommand>();
		final List<List<String>> commandFormulas = new ArrayList<List<String>>();
		for (Map.Entry<String, List<String>> m : missing.entrySet()) {
			final List<PrologTerm> stateTerms = new ArrayList<PrologTerm>();
			for (String formula : m.getValue())
				stateTerms.add(terms.get(formula));
			commands.add(new EvaluateRawTermsCommand(m.getKey(), stateTerms));
			commandFormulas.add(m.getValue());
		}
		for (int start = 0; start < commands.size(); start += BATCH) {
			if (monitor.isCanceled()) {
				result.error = "Stopped.";
				return result;
			}
			final int end = Math.min(commands.size(), start + BATCH);
			final List<EvaluateRawTermsCommand> batch = commands.subList(start,
					end);
			try {
				Animator.callQuietly(() -> {
					animator.execute(new ComposedCommand(batch));
					return null;
				});
			} catch (ProBException e) {
				// one by one: only the states where it fails have no value
				for (EvaluateRawTermsCommand command : batch)
					try {
						Animator.callQuietly(() -> {
							animator.execute(command);
							return null;
						});
					} catch (ProBException e2) {
						result.error = "ProB could not evaluate the formulas in some states (they have no value there): "
								+ e2.getMessage();
					}
			}
			for (int i = start; i < end; i++) {
				final EvaluateRawTermsCommand command = commands.get(i);
				final List<String> computed = command.getValues();
				final List<String> fs = commandFormulas.get(i);
				for (int f = 0; f < fs.size(); f++)
					result.values.computeIfAbsent(fs.get(f),
							k -> new HashMap<String, String>()).put(
							command.getStateId(),
							computed != null && f < computed.size() ? computed
									.get(f) : FAILED);
			}
		}
		return result;
	}

	/**
	 * finds the carrier sets that are the types of the formulas (e.g. an
	 * enumerated set COLOUR = {red, green, blue}) and their declared elements,
	 * for the formulas where this is not known yet
	 */
	private void findCarriers(final Animator animator,
			final List<String> formulas, final Result result) {
		final LanguageDependendAnimationPart ldp = animator
				.getLanguageDependendPart();
		for (String formula : formulas) {
			if (carriers.containsKey(formula))
				continue;
			List<String> elements = NO_CARRIER;
			try {
				if (ldp instanceof EventBAnimatorPart) {
					final EventBAnimatorPart eventB = (EventBAnimatorPart) ldp;
					final String set = eventB.carrierSetOf(formula);
					if (set != null)
						elements = eventB.enumeratedElements(set);
				}
			} catch (RuntimeException e) {
				// as without a carrier set
			}
			result.carriers.put(formula, elements);
		}
	}

	/** parses a formula; a predicate P is evaluated as bool(P) */
	private static void parse(final Animator animator, final String formula,
			final Result result) {
		final Map<String, PrologTerm> parsed = result.parsed;
		final Map<String, String> parseErrors = result.parseErrors;
		try {
			parsed.put(formula,
					CommandFormulas.parseExpression(animator, formula));
			return;
		} catch (ProBParseException expressionError) {
			try {
				CommandFormulas.parseFormula(animator, formula);
				// a predicate
				parsed.put(formula, CommandFormulas.parseExpression(animator,
						"bool(" + formula + ")"));
			} catch (ProBParseException e) {
				final String message = e.getMessage();
				parseErrors.put(formula, message == null ? "a syntax error"
						: message);
			}
		} catch (RuntimeException e) {
			parseErrors.put(formula, e.toString());
		}
	}

	// ------------------------------------------------------------ showing

	/** shows the known values of the history in the chart */
	private void showChart() {
		final Animator animator = Animator.getAnimator();
		if (!animator.isMachineLoaded() || chart.isDisposed())
			return;
		final History history = animator.getHistory();
		final HistoryItem[] items = history.getAllItems();
		final int current = history.getCurrentPosition();
		final String[] events = new String[items.length];
		for (int i = 0; i < items.length; i++)
			events[i] = i == 0 ? "" : eventName(items[i - 1].getOperation());

		notNumeric.clear();
		final List<ChartCanvas.Series> series = new ArrayList<ChartCanvas.Series>();
		final List<String> problems = new ArrayList<String>();
		for (Entry e : entries) {
			final ChartCanvas.Series s = series(e.formula, e.colour, items,
					problems);
			if (e.visible && s != null)
				series.add(s);
		}
		ChartCanvas.Series x = null;
		final String xFormula = xField.getText().trim();
		if (!xFormula.isEmpty()) {
			x = series(xFormula, 0, items, problems);
			if (x == null)
				problems.add(0, "The x axis is the history step.");
		}
		updateLabels();
		String message = null;
		if (series.isEmpty())
			message = entries.isEmpty() ? null
					: "No formula with numerical values is shown.";
		chart.showData(new ChartCanvas.Data(items.length, current, events,
				series, x), message);
		if (!problems.isEmpty())
			setStatus(String.join(" ", problems), true);
		else
			setStatus(items.length + (items.length == 1 ? " step" : " steps")
					+ " in the history, the current one is " + current
					+ ". Click a point to go to its step; the mouse wheel zooms, "
					+ "dragging moves, a double-click shows all steps.", false);
	}

	/**
	 * @return the series of a formula, or null if it has none (an error, or
	 *         no numerical values); adds the reason to problems
	 */
	private ChartCanvas.Series series(final String formula, final int colour,
			final HistoryItem[] items, final List<String> problems) {
		final String error = parseErrors.get(formula);
		if (error != null) {
			problems.add(formula + ": " + firstLine(error));
			return null;
		}
		final Map<String, String> known = values.get(formula);
		final double[] numbers = new double[items.length];
		final String[] texts = new String[items.length];
		Arrays.fill(numbers, Double.NaN);
		// an enumerated or deferred set: its elements in order, and the
		// values not among them (e.g. if ProB's set was cut off)
		final List<String> carrier = carriers.get(formula);
		final List<String> categories = carrier == null
				|| carrier == NO_CARRIER ? null : new ArrayList<String>(carrier);
		if (categories != null && categories.isEmpty())
			// a deferred set: its values in the history, e.g. S1, S2, S10
			categories.addAll(ChartNumbers.naturallySorted(texts(formula,
					items)));
		boolean any = false;
		boolean bool = true;
		String other = null;
		for (int i = 0; i < items.length; i++) {
			final State state = items[i].getState();
			final String text = known == null || state == null ? null : known
					.get(state.getId());
			if (text == null)
				continue;
			if (text.equals(FAILED)) {
				texts[i] = "could not be evaluated";
				continue;
			}
			texts[i] = text;
			final String t = text.trim();
			if (categories != null) {
				int k = categories.indexOf(t);
				if (k < 0) {
					categories.add(t);
					k = categories.size() - 1;
				}
				numbers[i] = k;
				any = true;
				continue;
			}
			if (t.equals("TRUE") || t.equals("FALSE")) {
				numbers[i] = t.equals("TRUE") ? 1 : 0;
				any = true;
				continue;
			}
			final double v = ChartNumbers.parse(t);
			if (Double.isNaN(v)) {
				if (other == null)
					other = t;
			} else {
				numbers[i] = v;
				any = true;
				bool = false;
			}
		}
		if (!any && other != null) {
			notNumeric.put(formula, other);
			problems.add(formula + " has no numerical value (e.g. "
					+ ChartNumbers.shorten(other, 40)
					+ "): use e.g. card(...) for a set.");
			return null;
		}
		return new ChartCanvas.Series(formula, colour, numbers, texts,
				!any ? null : categories != null ? categories : bool ? BOOLEANS
						: null);
	}

	/** the values of a formula in the history, without failures */
	private List<String> texts(final String formula, final HistoryItem[] items) {
		final Map<String, String> known = values.get(formula);
		final List<String> texts = new ArrayList<String>();
		if (known != null)
			for (HistoryItem item : items) {
				final State state = item.getState();
				final String text = state == null ? null : known.get(state
						.getId());
				if (text != null && !text.equals(FAILED))
					texts.add(text.trim());
			}
		return texts;
	}

	private static String firstLine(final String text) {
		final int nl = text.indexOf('\n');
		return nl < 0 ? text : text.substring(0, nl);
	}

	private static String eventName(final Operation operation) {
		if (operation == null)
			return "";
		final List<String> arguments = operation.getArguments();
		return arguments == null || arguments.isEmpty() ? operation.getName()
				: operation.getName() + "(" + String.join(", ", arguments)
						+ ")";
	}

	private void gotoStep(final int step) {
		final History history = Animator.getAnimator().getHistory();
		if (step < 0 || step >= history.size()
				|| step == history.getCurrentPosition())
			return;
		try {
			history.gotoPos(step);
		} catch (ProBException e) {
			setStatus("Could not go to step " + step + ": " + e.getMessage(),
					true);
		}
	}

	// ------------------------------------------------------------ saving

	private void saveCsv() {
		final Animator animator = Animator.getAnimator();
		if (!animator.isMachineLoaded() || entries.isEmpty()) {
			setStatus("There are no values to save.", false);
			return;
		}
		final String path = choose("*.csv", "Comma-separated values (*.csv)",
				"history_chart.csv");
		if (path == null)
			return;
		final HistoryItem[] items = animator.getHistory().getAllItems();
		final List<String> formulas = formulas();
		final StringBuilder text = new StringBuilder("Step,Event,State");
		for (String formula : formulas)
			text.append(',').append(csv(formula));
		text.append("\r\n");
		for (int i = 0; i < items.length; i++) {
			final State state = items[i].getState();
			text.append(i).append(',')
					.append(csv(i == 0 ? "" : eventName(items[i - 1]
							.getOperation()))).append(',')
					.append(csv(state == null ? "" : state.getId()));
			for (String formula : formulas) {
				final Map<String, String> known = values.get(formula);
				final String value = known == null || state == null ? null
						: known.get(state.getId());
				text.append(',').append(
						value == null || value.equals(FAILED) ? "" : csv(value));
			}
			text.append("\r\n");
		}
		try {
			Files.write(new File(path).toPath(),
					text.toString().getBytes(StandardCharsets.UTF_8));
			setStatus("Saved the values to " + path, false);
		} catch (IOException e) {
			setStatus("Could not save " + path + ": " + e.getMessage(), true);
		}
	}

	private static String csv(final String cell) {
		if (cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0
				|| cell.indexOf('\n') >= 0)
			return '"' + cell.replace("\"", "\"\"") + '"';
		return cell;
	}

	private void savePng() {
		final Rectangle area = chart.getClientArea();
		if (area.width < 10 || area.height < 10)
			return;
		final String path = choose("*.png", "PNG image (*.png)",
				"history_chart.png");
		if (path == null)
			return;
		final Image image = new Image(chart.getDisplay(), area.width,
				area.height);
		final GC gc = new GC(image);
		try {
			chart.paint(gc, area.width, area.height, false);
		} finally {
			gc.dispose();
		}
		try {
			final ImageLoader loader = new ImageLoader();
			loader.data = new ImageData[] { image.getImageData() };
			loader.save(path, SWT.IMAGE_PNG);
			setStatus("Saved the chart to " + path, false);
		} catch (RuntimeException e) {
			setStatus("Could not save " + path + ": " + e.getMessage(), true);
		} finally {
			image.dispose();
		}
	}

	private String choose(final String extension, final String name,
			final String file) {
		final FileDialog dialog = new FileDialog(getSite().getShell(), SWT.SAVE);
		dialog.setFilterExtensions(new String[] { extension });
		dialog.setFilterNames(new String[] { name });
		final String base = model == null ? file : GraphViewPart.fileName(model
				.getComponentName() + "_" + file.substring(0, file.indexOf('.')))
				+ file.substring(file.indexOf('.'));
		dialog.setFileName(base);
		dialog.setOverwrite(true);
		String path = dialog.open();
		if (path == null)
			return null;
		final String suffix = extension.substring(1);
		if (!path.toLowerCase(Locale.ROOT).endsWith(suffix))
			path += suffix;
		return path;
	}

	// ------------------------------------------------------------ helpers

	private void cancelJob() {
		if (job != null)
			job.cancel();
		job = null;
		updateAgain = false;
	}

	private void asyncExec(final Runnable runnable) {
		final Display display = Display.getDefault();
		if (display.isDisposed())
			return;
		display.asyncExec(() -> {
			if (chart != null && !chart.isDisposed())
				runnable.run();
		});
	}

	private void setStatus(final String message, final boolean error) {
		status.setText(message);
		status.setForeground(error ? status.getDisplay().getSystemColor(
				SWT.COLOR_RED) : null);
		status.getParent().layout();
	}

	@Override
	public void setFocus() {
		if (field != null && !field.isDisposed())
			field.setFocus();
	}

	@Override
	public void dispose() {
		StaticListenerRegistry.unregisterListener((ILifecycleListener) this);
		StaticListenerRegistry.unregisterListener((IAnimationListener) this);
		cancelJob();
		disposeImages();
		super.dispose();
	}
}
