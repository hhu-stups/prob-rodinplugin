/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.core.command;

import java.util.List;

import de.prob.parser.ISimplifiedROMap;
import de.prob.prolog.output.IPrologTermOutput;
import de.prob.prolog.term.ListPrologTerm;
import de.prob.prolog.term.PrologTerm;

/**
 * Evaluates formulas that are already parsed (raw ASTs, e.g. from
 * {@link CommandFormulas#parseExpression}) in a state, with ProB's
 * <code>evaluate_raw_expressions/3</code>, like
 * {@link EvaluateRawExpressionsCommand}. As the formulas are parsed and type
 * checked once, the command can be composed (see {@link ComposedCommand}) to
 * evaluate them in many states with one call, e.g. for the History Chart.
 */
public final class EvaluateRawTermsCommand implements IComposableCommand {

	private static final String VALUES = "Vals";

	private final String stateId;
	private final List<PrologTerm> formulas;
	private List<String> values;

	public EvaluateRawTermsCommand(final String stateId,
			final List<PrologTerm> formulas) {
		this.stateId = stateId;
		this.formulas = formulas;
	}

	public String getStateId() {
		return stateId;
	}

	/**
	 * @return the values as ProB prints them (e.g. "3", "TRUE" or a set), in
	 *         the order of the formulas; null before the command was executed
	 */
	public List<String> getValues() {
		return values;
	}

	@Override
	public void writeCommand(final IPrologTermOutput pout) {
		pout.openTerm("evaluate_raw_expressions");
		pout.printAtomOrNumber(stateId);
		pout.openList();
		for (PrologTerm formula : formulas)
			pout.printTerm(formula);
		pout.closeList();
		pout.printVariable(VALUES);
		pout.closeTerm();
	}

	@Override
	public void processResult(
			final ISimplifiedROMap<String, PrologTerm> bindings)
			throws CommandException {
		final PrologTerm result = bindings.get(VALUES);
		if (!(result instanceof ListPrologTerm))
			throw new CommandException("Unexpected result of ProB: " + result);
		values = PrologTerm.atomicStrings((ListPrologTerm) result);
	}
}
