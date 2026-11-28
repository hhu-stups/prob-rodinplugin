/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.theorymapping;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;

import de.prob.eventb.translator.TheoryMappingFiles;
import de.prob.eventb.translator.TheoryMappingFiles.AxiomaticOperator;
import de.prob.eventb.translator.TheoryMappingFiles.Theory;
import de.prob.eventb.translator.TheoryMappingLinks;
import de.prob.eventb.translator.TheoryMappingTemplate;
import de.prob.logging.Logger;

/**
 * Creates the theory mapping files (.ptm) of the theories a project uses, or
 * that are deployed in it: for each theory with axiomatic operators or types,
 * <code>T.ptm</code> in the theory's project, where ProB looks for it. A
 * {@link TheoryMappingDialog} first shows the theories, their operators and
 * files, and the user chooses which files are created or extended. A new
 * file has a line for each operator, with ProB's default if there is one
 * (see {@link TheoryMappingTemplate}); an existing file gets the operators it
 * does not map yet at its end. The files are opened in the editor.
 */
public final class CreateTheoryMappingFiles {

	private static final String TEXT_EDITOR = MappingFileEditor.ID;

	/** a theory with the state of its mapping file */
	public static final class Entry {
		public final Theory theory;
		public final IFile file;
		public final boolean exists;
		/** the operators the file maps (empty if it does not exist) */
		public final Set<String> mapped;
		/** the axiomatic operators and types the file does not map */
		public final List<AxiomaticOperator> missing;
		/** why the existing file cannot be read; then it is not changed */
		public final String readError;

		Entry(final Theory theory) {
			this.theory = theory;
			this.file = theory.mappingFile();
			this.exists = file.exists();
			Set<String> m;
			String error = null;
			try {
				m = TheoryMappingFiles.mappedOperators(theory);
			} catch (CoreException e) {
				m = Collections.emptySet();
				error = e.getMessage();
			}
			this.mapped = m;
			this.readError = error;
			final List<AxiomaticOperator> missing = new ArrayList<AxiomaticOperator>();
			for (AxiomaticOperator op : theory.operators)
				if (!m.contains(op.name))
					missing.add(op);
			this.missing = Collections.unmodifiableList(missing);
		}

		/** whether creating or extending the file would change it */
		public boolean needsWork() {
			return readError == null && (!exists || !missing.isEmpty());
		}
	}

	private CreateTheoryMappingFiles() {
	}

	/** makes the links in notices with ProB's messages work */
	public static void register() {
		TheoryMappingLinks.setCreator(CreateTheoryMappingFiles::run);
	}

	/**
	 * @return the theories with axiomatic operators or types the project uses
	 *         (or deploys); empty without the Theory plug-in
	 */
	public static List<Theory> theories(final IProject project) {
		if (project == null || !TheoryMappingFiles.isTheoryPluginInstalled())
			return Collections.emptyList();
		try {
			return TheoryMappingFiles.theoriesOf(project);
		} catch (CoreException | RuntimeException e) {
			return Collections.emptyList();
		}
	}

	/**
	 * Shows the theories of the project and their mapping files, then creates
	 * or extends the chosen ones; can be called from any thread
	 */
	public static void run(final IProject project) {
		if (!TheoryMappingFiles.isTheoryPluginInstalled()) {
			Logger.notifyUserNonModal(
					"The Theory plug-in is not installed: there are no theories to create ProB mapping files for.",
					null);
			return;
		}
		// in the background: probcli is asked for its tags and defaults, and
		// may first have to finish another command
		final Job job = new Job("Reading the theories of " + project.getName()) {
			@Override
			protected IStatus run(final IProgressMonitor monitor) {
				final List<Entry> entries = new ArrayList<Entry>();
				try {
					for (Theory theory : TheoryMappingFiles
							.theoriesOf(project))
						entries.add(new Entry(theory));
				} catch (CoreException e) {
					Logger.notifyUserNonModal(
							"Could not read the theories of "
									+ project.getName() + ".", e.getMessage());
					return Status.OK_STATUS;
				}
				if (entries.isEmpty()) {
					Logger.notifyUserNonModal(
							"Project "
									+ project.getName()
									+ " uses no theories with axiomatic operators or types: they need no ProB mapping file.",
							null);
					return Status.OK_STATUS;
				}
				final TheoryMappingTemplate template = MappingFileValidator
						.tags();
				final Display display = PlatformUI.isWorkbenchRunning() ? PlatformUI
						.getWorkbench().getDisplay() : null;
				if (display != null)
					display.asyncExec(() -> choose(project, entries, template));
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	private static void choose(final IProject project,
			final List<Entry> entries, final TheoryMappingTemplate template) {
		final IWorkbenchWindow window = PlatformUI.getWorkbench()
				.getActiveWorkbenchWindow();
		final Shell shell = window == null ? null : window.getShell();
		final TheoryMappingDialog dialog = new TheoryMappingDialog(shell,
				project, entries, template);
		if (dialog.open() != Window.OK || dialog.getChosen().isEmpty())
			return;
		final List<Entry> chosen = dialog.getChosen();
		final boolean overwrite = dialog.isOverwrite();
		final Job job = new Job("Creating ProB theory mapping files for "
				+ project.getName()) {
			@Override
			protected IStatus run(final IProgressMonitor monitor) {
				try {
					createFiles(project, chosen, template, overwrite);
				} catch (CoreException e) {
					Logger.notifyUserNonModal(
							"Could not create the ProB theory mapping files for "
									+ project.getName() + ".", e.getMessage());
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	private static void createFiles(final IProject project,
			final List<Entry> entries, final TheoryMappingTemplate template,
			final boolean overwrite) throws CoreException {
		final String date = LocalDate.now().toString();
		final List<IFile> changed = new ArrayList<IFile>();
		final StringBuilder details = new StringBuilder();
		ResourcesPlugin.getWorkspace().run(new IWorkspaceRunnable() {
			@Override
			public void run(final IProgressMonitor monitor) {
				for (Entry entry : entries) {
					final Theory theory = entry.theory;
					final IFile file = theory.mappingFile();
					try {
						if (overwrite && file.exists()) {
							final String text = template.newFile(theory.name,
									theory.project.getName(), theory.operators,
									date);
							// keepHistory: the old contents stay in the
							// local history
							file.setContents(bytes(text, file.getCharset()),
									true, true, null);
							changed.add(file);
							details.append("Overwrote ").append(file.getFullPath())
									.append('\n');
							continue;
						}
						if (!file.exists()) {
							final String text = template.newFile(theory.name,
									theory.project.getName(), theory.operators,
									date);
							// no setCharset: it would change the project's
							// settings and make Rodin rebuild the project
							file.create(bytes(text, theory.project
									.getDefaultCharset()), true, null);
							changed.add(file);
							details.append("Created ").append(file.getFullPath())
									.append('\n');
							continue;
						}
						// read again: the file may have changed meanwhile
						final Set<String> mapped = TheoryMappingFiles
								.mappedOperators(theory);
						final String additions = template.additions(
								theory.operators, mapped, date);
						if (additions == null) {
							details.append(file.getFullPath())
									.append(" already maps all axiomatic operators and types\n");
							continue;
						}
						file.appendContents(
								bytes(additions, file.getCharset()), true,
								true, null);
						changed.add(file);
						details.append("Added the missing operators to ")
								.append(file.getFullPath()).append('\n');
					} catch (CoreException e) {
						details.append("Could not create or change ")
								.append(file.getFullPath()).append(": ")
								.append(e.getMessage()).append('\n');
					}
				}
			}
		}, ResourcesPlugin.getWorkspace().getRoot(), 0, null);

		final String message = changed.isEmpty() ? "No ProB theory mapping file was created or changed for "
				+ project.getName() + "."
				: (changed.size() == 1 ? "1 ProB theory mapping file was"
						: changed.size() + " ProB theory mapping files were")
						+ (overwrite ? " created, extended or overwritten for "
								: " created or extended for ")
						+ project.getName()
						+ ". Operators with a default of ProB have a line with it; complete the lines marked TODO."
						+ " The animation and the disprover use the files the next time they load the model.";
		Logger.notifyUserNonModal(message, details.toString());
		final Display display = PlatformUI.isWorkbenchRunning() ? PlatformUI
				.getWorkbench().getDisplay() : null;
		if (display != null && !changed.isEmpty())
			display.asyncExec(() -> open(changed));
	}

	private static ByteArrayInputStream bytes(final String text,
			final String charset) {
		Charset cs;
		try {
			cs = Charset.forName(charset);
		} catch (IllegalArgumentException e) {
			cs = Charset.forName("UTF-8");
		}
		return new ByteArrayInputStream(text.getBytes(cs));
	}

	/** opens the files in the mapping file editor */
	static void open(final List<IFile> files) {
		final IWorkbenchWindow window = PlatformUI.getWorkbench()
				.getActiveWorkbenchWindow();
		final IWorkbenchPage page = window == null ? null : window
				.getActivePage();
		if (page == null)
			return;
		for (IFile file : files) {
			try {
				IDE.openEditor(page, file, TEXT_EDITOR);
			} catch (PartInitException e) {
				Logger.info("Could not open " + file.getFullPath() + ": "
						+ e.getMessage());
			}
		}
	}
}
