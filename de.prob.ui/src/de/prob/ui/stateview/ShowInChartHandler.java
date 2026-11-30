/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.stateview;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

import de.prob.core.Animator;
import de.prob.core.LanguageDependendAnimationPart;
import de.prob.core.langdep.EventBAnimatorPart;
import de.prob.ui.chart.HistoryChartViewPart;

/**
 * Adds the selected variables and formulas of the State view to the ProB
 * History Chart, which draws their values over the animation history. A set
 * (or relation) is added as card(...), its number of elements.
 */
public class ShowInChartHandler extends AbstractHandler {

	@Override
	public Object execute(final ExecutionEvent event) throws ExecutionException {
		// the selection of the tree the context menu belongs to; the
		// workbench selection may not yet reflect the right-clicked row
		ISelection selection = HandlerUtil.getActiveMenuSelection(event);
		if (selection == null)
			selection = HandlerUtil.getCurrentSelection(event);
		if (!(selection instanceof IStructuredSelection))
			return null;
		final IWorkbenchWindow window = HandlerUtil
				.getActiveWorkbenchWindowChecked(event);
		final HistoryChartViewPart view;
		try {
			view = (HistoryChartViewPart) window.getActivePage().showView(
					HistoryChartViewPart.VIEW_ID);
		} catch (PartInitException e) {
			throw new ExecutionException(
					"Could not open the ProB History Chart view", e);
		}
		for (Object element : ((IStructuredSelection) selection).toList()) {
			// the formula, not just the entry's label; a predicate is drawn
			// as bool(P)
			final String formula = StateFormulas.formulaOf(element);
			if (formula != null)
				view.addFormula(isSet(formula) ? "card(" + formula + ")"
						: formula);
		}
		return null;
	}

	/** a set (or relation) is drawn by its number of elements */
	private static boolean isSet(final String formula) {
		final LanguageDependendAnimationPart ldp = Animator.getAnimator()
				.getLanguageDependendPart();
		return ldp instanceof EventBAnimatorPart
				&& ((EventBAnimatorPart) ldp).isSetExpression(formula);
	}
}
