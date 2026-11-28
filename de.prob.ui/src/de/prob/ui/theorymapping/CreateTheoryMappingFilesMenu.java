/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.theorymapping;

import org.eclipse.core.expressions.IEvaluationContext;
import org.eclipse.core.resources.IProject;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.ISelectionService;
import org.eclipse.ui.ISources;
import org.eclipse.ui.actions.CompoundContributionItem;
import org.eclipse.ui.menus.CommandContributionItem;
import org.eclipse.ui.menus.CommandContributionItemParameter;
import org.eclipse.ui.menus.IWorkbenchContribution;
import org.eclipse.ui.services.IEvaluationService;
import org.eclipse.ui.services.IServiceLocator;

import de.prob.eventb.translator.TheoryMappingFiles;
import de.prob.logging.Logger;
import de.prob.ui.ProbUiPlugin;

/**
 * The Event-B Explorer's "Create ProB Theory Mapping Files for Project P..."
 * entry: it names the project whose theories are meant (also when a machine,
 * context or theory of it is selected). It is the command
 * <code>de.prob.ui.theorymapping.create</code>, whose
 * {@link CreateTheoryMappingFilesHandler} disables it if the project uses no
 * theory with axiomatic operators or types.
 */
public class CreateTheoryMappingFilesMenu extends CompoundContributionItem
		implements IWorkbenchContribution {

	static final String COMMAND_ID = "de.prob.ui.theorymapping.create";

	/** what the project's theories are, for the menu entry */
	enum Use {
		/** it uses theories with axiomatic operators or types */
		THEORIES,
		/** it uses none */
		NONE,
		/** they could not be read: the entry stays enabled */
		UNKNOWN
	}

	// the label and the handler's enablement ask for the same project when
	// the menu is shown: the theory path is read once
	private static IProject lastProject;
	private static Use lastUse;
	private static long lastTime;

	private IServiceLocator services;

	@Override
	public void initialize(final IServiceLocator serviceLocator) {
		this.services = serviceLocator;
	}

	/** @return whether the project uses theories with axiomatic operators */
	static synchronized Use use(final IProject project) {
		final long now = System.currentTimeMillis();
		if (project.equals(lastProject) && now - lastTime < 2000)
			return lastUse;
		Use use;
		try {
			use = TheoryMappingFiles.theoriesOf(project).isEmpty() ? Use.NONE
					: Use.THEORIES;
		} catch (Exception | LinkageError e) {
			Logger.info("Could not read the theories of " + project.getName()
					+ " for the menu: " + e);
			use = Use.UNKNOWN;
		}
		lastProject = project;
		lastUse = use;
		lastTime = now;
		return use;
	}

	@Override
	protected IContributionItem[] getContributionItems() {
		final IProject project = CreateTheoryMappingFilesHandler
				.project(firstSelected());
		// without the Theory plug-in there are no theories
		if (project == null || services == null
				|| !TheoryMappingFiles.isTheoryPluginInstalled())
			return new IContributionItem[0];
		final String name = escape(project.getName());
		final CommandContributionItemParameter p = new CommandContributionItemParameter(
				services, null, COMMAND_ID, CommandContributionItem.STYLE_PUSH);
		p.label = use(project) == Use.NONE ? "Create ProB Theory Mapping Files ("
				+ name + " uses no axiomatic theory operators)"
				: "Create ProB Theory Mapping Files for Project " + name + "...";
		p.icon = ProbUiPlugin.imageDescriptorFromPlugin(ProbUiPlugin.PLUGIN_ID,
				"icons/prob.png");
		return new IContributionItem[] { new CommandContributionItem(p) };
	}

	/** '&' would be taken as a mnemonic */
	private static String escape(final String text) {
		return text.replace("&", "&&");
	}

	private Object firstSelected() {
		ISelection selection = null;
		if (services != null) {
			final IEvaluationService evaluation = services
					.getService(IEvaluationService.class);
			final IEvaluationContext state = evaluation == null ? null
					: evaluation.getCurrentState();
			if (state != null)
				selection = selectionIn(state);
			if (selection == null) {
				final ISelectionService selections = services
						.getService(ISelectionService.class);
				if (selections != null)
					selection = selections.getSelection();
			}
		}
		return selection instanceof IStructuredSelection ? ((IStructuredSelection) selection)
				.getFirstElement() : null;
	}

	/** the selection in a menu's evaluation context, or null */
	static ISelection selectionIn(final IEvaluationContext state) {
		Object s = state.getVariable(ISources.ACTIVE_MENU_SELECTION_NAME);
		if (!(s instanceof IStructuredSelection))
			s = state.getVariable(ISources.ACTIVE_CURRENT_SELECTION_NAME);
		return s instanceof ISelection ? (ISelection) s : null;
	}
}
