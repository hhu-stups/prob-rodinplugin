package de.prob.ui.console;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import de.prob.core.Animator;
import de.prob.core.ILifecycleListener;
import de.prob.core.LanguageDependendAnimationPart;
import de.prob.core.command.CbcSolveCommand;
import de.prob.core.command.ComputeCoverageCommand;
import de.prob.core.command.ComputeCoverageCommand.ComputeCoverageResult;
import de.prob.core.command.GetCurrentPreferencesCommand;
import de.prob.core.command.GetPreferencesCommand;
import de.prob.core.command.GetVersionCommand;
import de.prob.core.command.EvaluationGetValuesCommand;
import de.prob.core.command.EvaluationGetValuesCommand.EvaluationResult;
import de.prob.core.command.EvaluationInsertFormulaCommand;
import de.prob.core.command.ExecuteRandomStepsCommand;
import de.prob.core.command.GetTraceCommand;
import de.prob.core.command.ModelCheckingCommand;
import de.prob.core.command.ModelCheckingResult;
import de.prob.core.command.ModelCheckingSearchOption;
import de.prob.core.command.ReplayTraceCommand;
import de.prob.core.command.ExecuteRandomStepsCommand.Outcome;
import de.prob.core.domainobjects.EvaluationElement;
import de.prob.core.domainobjects.History;
import de.prob.core.domainobjects.HistoryItem;
import de.prob.core.domainobjects.Operation;
import de.prob.core.domainobjects.ProBPreference;
import de.prob.core.domainobjects.State;
import de.prob.core.domainobjects.Variable;
import de.prob.core.langdep.EventBAnimatorPart;
import de.prob.core.langdep.EventBAnimatorPart.OpenFormula;
import de.prob.exceptions.ProBException;
import de.prob.parserbase.ProBParseException;
import de.prob.parserbase.ProBParserBaseAdapter;
import de.prob.prolog.term.PrologTerm;
import de.prob.ui.stateview.StateViewPart;
import de.prob.unicode.UnicodeTranslator;

/**
 * Evaluates the predicates and expressions entered in the ProB console in
 * the current state of the animator, using the same commands as the formulas
 * of the State view. Identifiers that do not belong to the model are treated
 * as existentially quantified: ProB's constraint solver searches values for
 * them. The other formulas are evaluated by the solver too (an expression E
 * as CONSOLE_RESULT = E), unless they need values of a state that is not
 * initialised.
 * 
 * Must not be called from the UI thread: it waits for ProB.
 */
public class ConsoleEvaluator implements ILifecycleListener {

	public enum Kind {
		/** a predicate that is true */
		TRUE,
		/** a predicate that is false */
		FALSE,
		/** the value of an expression */
		VALUE,
		/** not evaluated, e.g. no model loaded or not initialised */
		NOT_AVAILABLE,
		/** the solver found neither a solution nor that there is none */
		UNKNOWN,
		/** e.g. a syntax error or a well-definedness error */
		ERROR
	}

	public static final class Result {
		private final Kind kind;
		private final String text;

		public Result(final Kind kind, final String text) {
			this.kind = kind;
			this.text = text;
		}

		public Kind getKind() {
			return kind;
		}

		public String getText() {
			return text;
		}

		@Override
		public String toString() {
			return kind + ": " + text;
		}
	}

	/**
	 * The console commands for the solvers of cbc_timed_solve_with_opts, e.g.
	 * ":kodkod PRED"
	 */
	private static final Map<String, String> SOLVERS = createSolvers();

	private static Map<String, String> createSolvers() {
		final Map<String, String> solvers = new LinkedHashMap<String, String>();
		solvers.put("prob", CbcSolveCommand.DEFAULT_SOLVER);
		solvers.put("kodkod", "KODKOD");
		solvers.put("smt", "SMT_SUPPORTED_INTERPRETER");
		solvers.put("cdclt", "CDCLT");
		solvers.put("sat", "SAT");
		solvers.put("satz3", "SATZ3");
		solvers.put("z3", "Z3");
		solvers.put("z3cns", "Z3CNS");
		solvers.put("z3axm", "Z3AXM");
		solvers.put("cvc4", "CVC4");
		return Collections.unmodifiableMap(solvers);
	}

	/**
	 * The formulas sent to ProB, so that each one is inserted only once per
	 * loaded model
	 */
	private final Map<String, EvaluationElement> elements = new ConcurrentHashMap<String, EvaluationElement>();

	// set from the UI thread
	private volatile boolean showSolveTime = true;

	/** whether results of the constraint solver include its solve time */
	public void setShowSolveTime(final boolean showSolveTime) {
		this.showSolveTime = showSolveTime;
	}

	/**
	 * A new model has been loaded: the inserted formulas are no longer valid
	 */
	@Override
	public void reset() {
		elements.clear();
	}

	public Result evaluate(final String input) throws ProBException {
		return evaluate(input, null);
	}

	/**
	 * @param monitor
	 *            the job's, e.g. to stop ":animate N" when it is cancelled;
	 *            may be null
	 */
	public Result evaluate(final String input, final IProgressMonitor monitor)
			throws ProBException {
		final String formula = input.trim();
		final Animator animator = Animator.getAnimator();
		if (commandArgument(formula, "version") != null)
			return describeVersion(animator);
		if (commandArgument(formula, "reload") != null)
			return reload(animator);
		if (!animator.isMachineLoaded())
			return new Result(Kind.NOT_AVAILABLE, "No model is being animated.");
		final String typeArgument = commandArgument(formula, "type");
		if (typeArgument != null)
			return describeType(animator, typeArgument);
		if (commandArgument(formula, "states") != null)
			return describeStateSpace(animator);
		String mcArgument = commandArgument(formula, "mc");
		if (mcArgument == null)
			mcArgument = commandArgument(formula, "model-check");
		if (mcArgument != null)
			return modelCheck(animator, mcArgument, monitor);
		final String prefsArgument = commandArgument(formula, "prefs");
		if (prefsArgument != null)
			return describePreferences(animator, prefsArgument);
		final String ltlArgument = commandArgument(formula, "ltl");
		if (ltlArgument != null)
			return ConsoleChecks.ltl(animator, ltlArgument, monitor);
		final String cbcArgument = commandArgument(formula, "cbc");
		if (cbcArgument != null)
			return ConsoleChecks.cbc(animator, cbcArgument);
		final State state = animator.getCurrentState();
		if (state == null)
			return new Result(Kind.NOT_AVAILABLE, "There is no current state.");
		if (commandArgument(formula, "state") != null)
			return describeState(state);
		final String animateArgument = commandArgument(formula, "animate");
		if (animateArgument != null)
			return animate(animator, animateArgument, monitor);
		final String backArgument = commandArgument(formula, "back");
		if (backArgument != null)
			return moveInHistory(animator, backArgument, -1);
		final String forwardArgument = commandArgument(formula, "forward");
		if (forwardArgument != null)
			return moveInHistory(animator, forwardArgument, 1);
		if (isSolverCommand(formula))
			return solveWith(animator, state, formula);

		final LanguageDependendAnimationPart ldp = animator
				.getLanguageDependendPart();
		if (ldp == null)
			return new Result(Kind.NOT_AVAILABLE,
					"Formulas cannot be parsed for this model.");
		// decided each time: whether an expression goes to the solver
		// depends on the state
		if (ldp instanceof EventBAnimatorPart) {
			final OpenFormula open;
			try {
				open = ((EventBAnimatorPart) ldp).parseOpenFormula(formula);
			} catch (ProBParseException e) {
				return new Result(Kind.ERROR, e.getMessage());
			}
			if (!open.getFreeIdentifiers().isEmpty()
					|| useSolver(open, state))
				return solve(animator, state, open,
						CbcSolveCommand.DEFAULT_SOLVER);
		}

		EvaluationElement element = elements.get(formula);
		if (element == null) {
			final PrologTerm parsed;
			try {
				parsed = parse(new ProBParserBaseAdapter(ldp), formula);
			} catch (ProBParseException e) {
				return new Result(Kind.ERROR, e.getMessage());
			}
			element = EvaluationInsertFormulaCommand.insertFormula(parsed);
			elements.put(formula, element);
		}

		final EvaluationGetValuesCommand cmd = new EvaluationGetValuesCommand(
				state.getId(), Collections.singleton(element));
		animator.execute(cmd);
		return toResult(cmd.getResult().get(element));
	}

	/**
	 * Like "Add new Formula" in the State view: a predicate if possible,
	 * otherwise an expression
	 */
	private static PrologTerm parse(final ProBParserBaseAdapter parser,
			final String formula) throws ProBParseException {
		try {
			return parser.parsePredicate(formula, false);
		} catch (ProBParseException predicateError) {
			try {
				return parser.parseExpression(formula, false);
			} catch (ProBParseException expressionError) {
				// expressions are entered more often than predicates, so the
				// message for the expression is usually the relevant one
				throw expressionError;
			}
		}
	}

	/**
	 * @return the argument of the command, e.g. "F" for ":type F" (also if
	 *         ':' has become '\u2208'), "" if there is none, null if the
	 *         input is not this command
	 */
	private static String commandArgument(final String input,
			final String command) {
		if (!isSolverCommand(input))
			return null;
		final String rest = input.substring(1);
		if (!rest.startsWith(command))
			return null;
		final String argument = rest.substring(command.length());
		if (!argument.isEmpty() && !Character.isWhitespace(argument.charAt(0)))
			return null; // another command, e.g. ":types"
		return argument.trim();
	}

	/**
	 * ":reload": loads the animated model again, like a double-click on the
	 * State view's model label
	 */
	private static Result reload(final Animator animator)
			throws ProBException {
		final LanguageDependendAnimationPart ldp = animator
				.getLanguageDependendPart();
		final String name = ldp instanceof EventBAnimatorPart ? ((EventBAnimatorPart) ldp)
				.getRoot().getComponentName() : "the model";
		if (!StateViewPart.reloadModel())
			return new Result(Kind.NOT_AVAILABLE,
					"No model is being animated.");
		return new Result(Kind.VALUE, "--- Reloaded " + name
				+ ": the results above are for the previous version ---");
	}

	/** the time ProB model checks before it answers, as in ModelCheckingJob */
	private static final int MC_CHUNK_MS = 500;
	/** ProB's maximum per call without a limit (see do_modelchecking/4) */
	private static final int MC_DEFAULT_MAX = 100000;

	/**
	 * ":mc [N]" or ":model-check [N]": model checks the model, with the
	 * options last chosen in the model checking dialog, until the state space
	 * is explored, an error is found, it is cancelled, or (if N is given) N
	 * states were checked in this run; it continues where the last model
	 * checking stopped. A state with an error becomes the current state.
	 */
	private static Result modelCheck(final Animator animator,
			final String argument, final IProgressMonitor monitor)
			throws ProBException {
		Integer max = null;
		if (!argument.isEmpty()) {
			try {
				max = Integer.valueOf(argument);
			} catch (NumberFormatException e) {
				max = 0;
			}
			if (max < 1)
				return new Result(Kind.ERROR,
						"Usage: :mc [N] (or :model-check [N]), with a maximum number of states N > 0");
		}
		final List<String> options = new ArrayList<String>();
		for (ModelCheckingSearchOption option : ModelCheckingSearchOption
				.values())
			if (option.isEnabledByDefault())
				options.add(option.name());
		ModelCheckingResult<ModelCheckingCommand.Result> result = null;
		int checked = 0;
		boolean cancelled = false;
		final long start = System.currentTimeMillis();
		while (true) {
			if (monitor != null && monitor.isCanceled()) {
				cancelled = true;
				break;
			}
			try {
				// e.g. the UI thread may wait for the animator
				animator.letWaitingCommandsRun();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				cancelled = true;
				break;
			}
			final int limit = max == null ? MC_DEFAULT_MAX : max - checked;
			try {
				result = max == null ? ModelCheckingCommand.modelcheck(
						animator, MC_CHUNK_MS, options) : ModelCheckingCommand
						.modelcheck(animator, limit, MC_CHUNK_MS, options);
			} catch (ProBException e) {
				if (monitor != null && monitor.isCanceled()) {
					cancelled = true; // ProB was interrupted
					break;
				}
				throw e;
			}
			// only for the first call, as in ModelCheckingJob
			options.remove(ModelCheckingSearchOption.inspect_existing_nodes
					.name());
			if (monitor != null)
				monitor.subTask("States: " + result.getNumStates()
						+ " (processed " + result.getProcessedTotal() + ")");
			if (result.getResult().isAbort())
				break;
			if (max != null) {
				checked += ModelCheckingCommand.statesCheckedInCall(result,
						limit);
				if (checked >= max)
					break;
			}
		}
		return describeModelChecking(animator, result, max, cancelled,
				System.currentTimeMillis() - start);
	}

	private static Result describeModelChecking(final Animator animator,
			final ModelCheckingResult<ModelCheckingCommand.Result> result,
			final Integer max, final boolean cancelled, final long millis)
			throws ProBException {
		if (result == null)
			return new Result(Kind.UNKNOWN, "Model checking cancelled.");
		final StringBuilder sb = new StringBuilder();
		Kind kind;
		boolean errorState = false;
		switch (result.getResult()) {
		case ok:
			sb.append("No error found: all states were checked.");
			kind = Kind.TRUE;
			break;
		case ok_not_all_nodes_considered:
			sb.append("No error found, but not all transitions were computed for some states (e.g. because of MAX_OPERATIONS or a time-out).");
			kind = Kind.UNKNOWN;
			break;
		case full_coverage:
			sb.append("No error found: all events are covered (model checking stops then, as chosen in the model checking dialog).");
			kind = Kind.TRUE;
			break;
		case not_yet_finished:
			sb.append(cancelled ? "Cancelled. " : "")
					.append(max != null && !cancelled ? "Checked " + max
							+ " states. " : "")
					.append("No error found so far, but the state space is not fully explored; :mc continues.");
			kind = Kind.UNKNOWN;
			break;
		case deadlock:
			sb.append("Deadlock found!");
			kind = Kind.FALSE;
			errorState = true;
			break;
		case invariant_violation:
			sb.append("Invariant violation found!");
			kind = Kind.FALSE;
			errorState = true;
			break;
		case assertion_violation:
			sb.append("Theorem violation found!");
			kind = Kind.FALSE;
			errorState = true;
			break;
		case state_error:
			sb.append("State error found (e.g. an event error)!");
			kind = Kind.FALSE;
			errorState = true;
			break;
		case well_definedness_error:
			sb.append("Well-definedness error found!");
			kind = Kind.FALSE;
			errorState = true;
			break;
		default:
			sb.append("Model checking stopped with an error.");
			kind = Kind.FALSE;
			errorState = true;
		}
		sb.append("\nState space: ").append(result.getNumStates())
				.append(" states, ").append(result.getNumTransitions())
				.append(" transitions, ").append(result.getProcessedTotal())
				.append(" processed");
		sb.append(" (").append(millis < 10000 ? millis + " ms" : millis / 1000
				+ " s").append(")");
		if (errorState) {
			final List<String> trace = GetTraceCommand.getTrace(animator);
			// the error state becomes the current state, as after the dialog
			ReplayTraceCommand.replay(animator);
			sb.append("\nThe state with the error is now the current state");
			if (trace != null && !trace.isEmpty())
				sb.append(", reached by ").append(trace.size())
						.append(trace.size() == 1 ? " step: " : " steps: ")
						.append(shortTrace(trace));
			else
				sb.append('.');
		}
		return new Result(kind, sb.toString());
	}

	/** @return the steps, or the first and last ones of a long trace */
	private static String shortTrace(final List<String> trace) {
		final int max = 12;
		if (trace.size() <= max)
			return UnicodeTranslator.toUnicode(String.join(", ", trace));
		return UnicodeTranslator.toUnicode(String.join(", ",
				trace.subList(0, 4))
				+ ", ... , "
				+ String.join(", ", trace.subList(trace.size() - 6,
						trace.size())));
	}

	/**
	 * ":animate [N]": executes N random enabled events (1 by default), like
	 * "Animate N Steps" in the Operations view; stops in a deadlock or when
	 * the invariant is violated
	 */
	private static Result animate(final Animator animator,
			final String argument, final IProgressMonitor monitor)
			throws ProBException {
		int count = 1;
		if (!argument.isEmpty()) {
			try {
				count = Integer.parseInt(argument);
			} catch (NumberFormatException e) {
				count = 0;
			}
			if (count < 1)
				return new Result(Kind.ERROR,
						"Usage: :animate [N], with a number of steps N > 0");
		}
		final Outcome outcome = ExecuteRandomStepsCommand.execute(animator,
				count, monitor);
		final StringBuilder sb = new StringBuilder("Executed ")
				.append(outcome.steps).append(
						outcome.steps == 1 ? " random step" : " random steps");
		if (outcome.steps < count)
			sb.append(" of ").append(count);
		if (outcome.last != null)
			sb.append(", the last one: ").append(
					UnicodeTranslator.toUnicode(outcome.last.toString()));
		final State reached = animator.getCurrentState();
		if (reached != null)
			sb.append("\nNow in state ").append(reached.getId());
		switch (outcome.stop) {
		case DEADLOCK:
			sb.append("\nStopped: deadlock, no event is enabled.");
			return new Result(Kind.UNKNOWN, sb.toString());
		case INVARIANT_VIOLATED:
			sb.append("\nStopped: the invariant is violated.");
			return new Result(Kind.FALSE, sb.toString());
		case CANCELLED:
			sb.append("\nCancelled.");
			return new Result(Kind.UNKNOWN, sb.toString());
		default:
			return new Result(Kind.VALUE, sb.toString());
		}
	}

	/**
	 * ":back [N]" / ":forward [N]": N steps (1 by default) back or forward in
	 * the animation history, like the Back and Forward buttons; as far as
	 * possible if there are fewer steps
	 */
	private static Result moveInHistory(final Animator animator,
			final String argument, final int direction) throws ProBException {
		final String command = direction < 0 ? "back" : "forward";
		int count = 1;
		if (!argument.isEmpty()) {
			try {
				count = Integer.parseInt(argument);
			} catch (NumberFormatException e) {
				count = 0;
			}
			if (count < 1)
				return new Result(Kind.ERROR, "Usage: :" + command
						+ " [N], with a number of steps N > 0");
		}
		final History history = animator.getHistory();
		if (history == null || history.isEmpty())
			return new Result(Kind.NOT_AVAILABLE, "The history is empty.");
		final int from = history.getCurrentPosition();
		final int to = direction < 0 ? Math.max(0, from - count) : Math.min(
				history.size() - 1, from + count);
		if (to == from)
			return new Result(Kind.UNKNOWN, direction < 0 ? "Already at the start of the history."
					: "Already at the end of the history: there is no step to go forward to.");
		// the events of the steps undone or redone, oldest first; the
		// operation of an item leads from its state to the next one
		final List<String> events = new ArrayList<String>();
		for (int i = Math.min(from, to); i < Math.max(from, to); i++) {
			final HistoryItem item = history.getHistoryItem(i - from);
			final Operation op = item == null ? null : item.getOperation();
			events.add(op == null ? "?" : UnicodeTranslator.toUnicode(op
					.getName()));
		}
		history.gotoPos(to);
		final int steps = Math.abs(to - from);
		final StringBuilder sb = new StringBuilder(direction < 0 ? "Went back "
				: "Went forward ").append(steps).append(
				steps == 1 ? " step" : " steps");
		if (steps < count)
			sb.append(" of ").append(count).append(
					direction < 0 ? " (the start of the history)"
							: " (the end of the history)");
		sb.append(direction < 0 ? ", undoing: " : ", redoing: ").append(
				shortList(events));
		final State reached = animator.getCurrentState();
		if (reached != null)
			sb.append("\nNow in state ").append(reached.getId());
		sb.append(" (position ").append(to).append(" of ")
				.append(history.size() - 1).append(" in the history)");
		return new Result(Kind.VALUE, sb.toString());
	}

	/** the names, with "..." in the middle if there are many */
	private static String shortList(final List<String> names) {
		if (names.size() <= 10)
			return String.join(", ", names);
		return String.join(", ", names.subList(0, 4)) + ", ... , "
				+ String.join(", ", names.subList(names.size() - 6,
						names.size()));
	}

	/**
	 * ":state": the current state as known to the plug-in, without asking
	 * ProB
	 */
	private static Result describeState(final State state) {
		final StringBuilder sb = new StringBuilder("State ").append(
				state.getId()).append(": ");
		sb.append(state.isInitialized() ? "initialised" : "not initialised");
		if (state.isInvariantViolated())
			sb.append(", INVARIANT VIOLATED");
		if (state.isTimeoutOccured())
			sb.append(", time-out occurred");
		if (state.isMaxOperationReached())
			sb.append(", maximum number of events reached");
		if (state.hasStateBasedErrors())
			sb.append(", ").append(state.getStateBasedErrors().size())
					.append(" error(s), see the Event Error View");
		for (Map.Entry<String, Variable> entry : new TreeMap<String, Variable>(
				state.getValues()).entrySet()) {
			final String value = entry.getValue().getValue();
			sb.append("\n  ").append(entry.getKey()).append(" = ")
					.append(value == null ? "?" : value);
		}
		final Set<String> events = new TreeSet<String>();
		for (Operation operation : state.getEnabledOperations())
			events.add(operation.getName());
		sb.append("\nEnabled events: ").append(
				events.isEmpty() ? "none" : String.join(", ", events));
		return new Result(Kind.VALUE, sb.toString());
	}

	/**
	 * ":states": statistics about the state space explored so far (as in
	 * the Coverage table): its states and transitions, the states by kind
	 * and the transitions by event
	 */
	private static Result describeStateSpace(final Animator animator)
			throws ProBException {
		final ComputeCoverageResult coverage = ComputeCoverageCommand
				.getCoverage(animator);
		final StringBuilder sb = new StringBuilder("State space: ")
				.append(coverage.getTotalNumberOfNodes()).append(" state(s), ")
				.append(coverage.getTotalNumberOfTransitions())
				.append(" transition(s)");
		final Map<String, String> states = counts(coverage.getNodes());
		// the total is already in the first line
		states.remove("total");
		appendCounts(sb, "States", states);
		appendCounts(sb, "Transitions per event", counts(coverage.getOps()));
		final List<String> uncovered = new ArrayList<String>();
		for (String event : coverage.getUncovered())
			uncovered.add(eventName(event));
		sb.append("\nEvents not yet executed: ").append(
				uncovered.isEmpty() ? "none" : String.join(", ", uncovered));
		return new Result(Kind.VALUE, sb.toString());
	}

	/** @return the entries "name:number" of ProB's coverage, by name */
	private static Map<String, String> counts(final List<String> entries) {
		final Map<String, String> counts = new LinkedHashMap<String, String>();
		for (String entry : entries) {
			final int colon = entry.lastIndexOf(':');
			if (colon > 0)
				counts.put(eventName(entry.substring(0, colon)),
						entry.substring(colon + 1));
			else
				counts.put(entry, "?");
		}
		return counts;
	}

	private static void appendCounts(final StringBuilder sb,
			final String title, final Map<String, String> counts) {
		if (counts.isEmpty())
			return;
		int width = 0;
		for (String name : counts.keySet())
			width = Math.max(width, name.length());
		sb.append("\n").append(title).append(':');
		for (Map.Entry<String, String> entry : counts.entrySet()) {
			sb.append("\n  ").append(entry.getKey()).append(':');
			for (int i = entry.getKey().length(); i <= width; i++)
				sb.append(' ');
			sb.append(entry.getValue());
		}
	}

	/**
	 * @return the name of an event as in Rodin, e.g. INITIALISATION for
	 *         ProB's $initialise_machine; other names (such as the kinds of
	 *         states, e.g. invariant_violated) are readable as they are
	 */
	private static String eventName(final String name) {
		if (name.equals("$initialise_machine"))
			return "INITIALISATION";
		if (name.equals("$setup_constants"))
			return "SETUP_CONTEXT";
		if (name.equals("$partial_setup_constants"))
			return "PARTIAL_SETUP_CONTEXT";
		return name;
	}

	/**
	 * ":version": the versions of probcli (if it is running, i.e. a model is
	 * loaded), of the plug-ins, of Rodin's Event-B core and of Java
	 */
	private static Result describeVersion(final Animator animator)
			throws ProBException {
		final StringBuilder sb = new StringBuilder();
		if (animator.isMachineLoaded()) {
			final GetVersionCommand version = GetVersionCommand
					.getVersion(animator);
			sb.append("ProB (probcli) ").append(version.getVersion());
			sb.append("\n  Revision:     ").append(version.getRevision());
			sb.append("\n  Last changed: ").append(version.getLastChanged());
			sb.append("\n  Prolog:       ").append(version.getProlog());
		} else {
			sb.append("ProB (probcli): start an animation to see its version");
		}
		sb.append("\nPlug-ins");
		bundleVersion(sb, "de.prob.core", "ProB core");
		bundleVersion(sb, "de.prob.ui", "ProB UI");
		bundleVersion(sb, "org.eventb.core", "Rodin Event-B core");
		sb.append("\nJava ").append(System.getProperty("java.version"))
				.append(" (").append(System.getProperty("java.vendor"))
				.append(')');
		return new Result(Kind.VALUE, sb.toString());
	}

	private static void bundleVersion(final StringBuilder sb,
			final String bundleId, final String name) {
		final Bundle bundle = Platform.getBundle(bundleId);
		if (bundle == null)
			return;
		final String label = "  " + name + ":";
		sb.append("\n").append(label);
		for (int i = label.length(); i < 24; i++)
			sb.append(' ');
		sb.append(bundle.getVersion());
	}

	/**
	 * ":prefs [TEXT]": the current values of ProB's preferences, only those
	 * whose name contains TEXT (ignoring case) if given
	 */
	private static Result describePreferences(final Animator animator,
			final String filter) throws ProBException {
		final Map<String, String> values = GetCurrentPreferencesCommand
				.getCurrentPreferences(animator);
		final Map<String, String> defaults = new HashMap<String, String>();
		for (ProBPreference pref : GetPreferencesCommand
				.getPreferences(animator))
			defaults.put(pref.name, pref.defaultValue);
		final String lowerFilter = filter.toLowerCase(Locale.ROOT);
		final StringBuilder sb = new StringBuilder();
		int count = 0;
		for (Map.Entry<String, String> entry : values.entrySet()) {
			final String name = entry.getKey();
			if (!name.toLowerCase(Locale.ROOT).contains(lowerFilter))
				continue;
			count++;
			sb.append("\n  ").append(name).append(" = ")
					.append(entry.getValue());
			final String defaultValue = defaults.get(name);
			if (defaultValue != null
					&& !defaultValue.equals(entry.getValue()))
				sb.append("   (default: ").append(defaultValue).append(')');
		}
		return new Result(Kind.VALUE, count + " preference(s)"
				+ (filter.isEmpty() ? "" : " containing \"" + filter + "\"")
				+ sb);
	}

	/** ":type F": the type of F, computed by Rodin's type checker */
	private static Result describeType(final Animator animator,
			final String formula) {
		if (formula.isEmpty())
			return new Result(Kind.ERROR, "Usage: :type FORMULA");
		final LanguageDependendAnimationPart ldp = animator
				.getLanguageDependendPart();
		if (!(ldp instanceof EventBAnimatorPart))
			return new Result(Kind.NOT_AVAILABLE,
					"Types are only available for Event-B models.");
		try {
			return new Result(Kind.VALUE,
					((EventBAnimatorPart) ldp).describeType(formula));
		} catch (ProBParseException e) {
			return new Result(Kind.ERROR, e.getMessage());
		}
	}

	private static boolean isSolverCommand(final String formula) {
		// with "Type Mathematical Symbols", ':' may have become '\u2208'
		return formula.startsWith(":") || formula.startsWith("\u2208");
	}

	/**
	 * Input like ":kodkod PRED": solves PRED with the given solver, also if
	 * it has no free identifiers
	 */
	private Result solveWith(final Animator animator, final State state,
			final String input) throws ProBException {
		final String command = input.substring(1);
		int end = 0;
		while (end < command.length()
				&& !Character.isWhitespace(command.charAt(end)))
			end++;
		final String name = command.substring(0, end);
		final String solver = SOLVERS.get(name.toLowerCase(Locale.ROOT));
		if (solver == null)
			return new Result(Kind.ERROR, "Unknown command :" + name
					+ ", available: :help, :x, :clear, :type, :state, :animate, :back, :forward, :mc, :ltl, :cbc, :reload, :table, :graph, :chart, :states, :prefs, :version, "
					+ solverCommands());
		final String formula = command.substring(end).trim();
		if (formula.isEmpty())
			return new Result(Kind.ERROR, "Usage: :" + name + " PRED");
		final LanguageDependendAnimationPart ldp = animator
				.getLanguageDependendPart();
		if (!(ldp instanceof EventBAnimatorPart))
			return new Result(Kind.NOT_AVAILABLE,
					"The solvers are only available for Event-B models.");
		final OpenFormula open;
		try {
			open = ((EventBAnimatorPart) ldp).parseOpenFormula(formula);
		} catch (ProBParseException e) {
			return new Result(Kind.ERROR, e.getMessage());
		}
		return solve(animator, state, open, solver);
	}

	/** @return true for the name of a solver command, e.g. "kodkod" */
	public static boolean isSolverName(final String name) {
		return SOLVERS.containsKey(name.toLowerCase(Locale.ROOT));
	}

	/** @return the console commands of the solvers, e.g. ":kodkod" */
	public static String solverCommands() {
		final StringBuilder sb = new StringBuilder();
		for (String name : SOLVERS.keySet()) {
			if (sb.length() > 0)
				sb.append(", ");
			sb.append(':').append(name);
		}
		return sb.toString();
	}

	/**
	 * Lets a solver find values for the free identifiers, the identifiers of
	 * the model have their values in the current state
	 */
	private Result solve(final Animator animator, final State state,
			final OpenFormula formula, final String solver)
			throws ProBException {
		final CbcSolveCommand cmd = CbcSolveCommand.solve(animator, solver,
				state.getId(), formula.getSolverPredicate());
		switch (cmd.getOutcome()) {
		case SOLUTION:
			final Map<String, String> solution = cmd.getSolution();
			final StringBuilder sb = new StringBuilder();
			if (formula.isPredicate()) {
				sb.append("TRUE");
			} else {
				sb.append(valueOf(solution, formula.getResultIdentifier()));
			}
			// predicate: one identifier per line; expression: the values the
			// result was computed for. The solution also contains the
			// identifiers of the model, they are not shown.
			boolean first = true;
			for (String id : formula.getFreeIdentifiers()) {
				if (formula.isPredicate())
					sb.append("\n  ");
				else
					sb.append(first ? "\n  for " : ", ");
				first = false;
				sb.append(id).append(" = ").append(valueOf(solution, id));
			}
			sb.append(time(cmd));
			return new Result(formula.isPredicate() ? Kind.TRUE : Kind.VALUE,
					sb.toString());
		case NO_SOLUTION:
			return formula.isPredicate() ? new Result(Kind.FALSE,
					(formula.getFreeIdentifiers().isEmpty() ? "FALSE"
							: "FALSE (no solution exists)") + time(cmd))
					: new Result(
					Kind.ERROR, "The expression has no value." + time(cmd));
		case UNKNOWN:
			return new Result(Kind.UNKNOWN, "UNKNOWN: no solution found"
					+ reason(cmd) + time(cmd));
		default:
			return new Result(Kind.ERROR, "ProB could not solve the formula"
					+ reason(cmd) + time(cmd));
		}
	}

	private String time(final CbcSolveCommand cmd) {
		if (!showSolveTime)
			return "";
		return "\n  (solved by " + cmd.getSolver() + " in "
				+ cmd.getMilliseconds() + " ms)";
	}

	/**
	 * Formulas without free identifiers are also evaluated by the solver (an
	 * expression E as CONSOLE_RESULT = E), except if they use identifiers of
	 * the model in a state that is not initialised: the solver would then
	 * choose values for them
	 */
	private static boolean useSolver(final OpenFormula formula,
			final State state) {
		return state.isInitialized() || !formula.usesModelIdentifiers();
	}

	private static String valueOf(final Map<String, String> solution,
			final String id) {
		final String value = solution.get(id);
		return value == null ? "?" : UnicodeTranslator.toUnicode(value);
	}

	private static String reason(final CbcSolveCommand cmd) {
		return cmd.getReason() == null ? "." : " (" + cmd.getReason() + ").";
	}

	private static Result toResult(final EvaluationResult result) {
		if (result == null)
			return new Result(Kind.ERROR, "ProB returned no value.");
		if (!result.isActive())
			return new Result(Kind.NOT_AVAILABLE,
					"Not available in the current state (e.g. the machine is not initialised yet).");
		if (result.hasError())
			return new Result(Kind.ERROR, result.getText());
		if (result.isPredicate())
			return new Result(result.isPredicateTrue() ? Kind.TRUE : Kind.FALSE,
					result.getText());
		return new Result(Kind.VALUE, result.getText());
	}

}
