/**
 * (c) 2026 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package de.prob.ui.theorymapping;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.IMessageProvider;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import de.prob.core.command.GetTheoryMappingTargetsCommand.Default;
import de.prob.eventb.translator.TheoryMappingFiles.AxiomaticOperator;
import de.prob.eventb.translator.TheoryMappingTemplate;
import de.prob.ui.theorymapping.CreateTheoryMappingFiles.Entry;

/**
 * Lists the theories with axiomatic operators or types that a project uses,
 * with their mapping files (.ptm), and lets the user choose which files are
 * created or extended. Below, the operators of the selected theory: whether
 * the file maps them and ProB's default for them.
 */
final class TheoryMappingDialog extends TitleAreaDialog {

	private static final int OPEN_ID = IDialogConstants.CLIENT_ID + 1;

	private final IProject project;
	private final List<Entry> entries;
	private final TheoryMappingTemplate template;
	private final List<Entry> chosen = new ArrayList<Entry>();
	private boolean overwrite;

	private CheckboxTableViewer theories;
	private TableViewer operators;
	private Label operatorsLabel;
	private Button overwriteButton;

	TheoryMappingDialog(final Shell parent, final IProject project,
			final List<Entry> entries, final TheoryMappingTemplate template) {
		super(parent);
		this.project = project;
		this.entries = entries;
		this.template = template;
		setShellStyle(getShellStyle() | SWT.RESIZE | SWT.MAX);
	}

	/** @return the entries whose files are to be created or extended */
	List<Entry> getChosen() {
		return Collections.unmodifiableList(chosen);
	}

	/** @return whether the chosen existing files are replaced by new ones */
	boolean isOverwrite() {
		return overwrite;
	}

	/** whether the entry's file can be chosen */
	private boolean choosable(final Entry entry) {
		return entry.needsWork() || overwrite && entry.exists;
	}

	@Override
	protected void configureShell(final Shell shell) {
		super.configureShell(shell);
		shell.setText("Create ProB Theory Mapping Files");
	}

	@Override
	protected Point getInitialSize() {
		return new Point(820, 560);
	}

	@Override
	protected Control createDialogArea(final Composite parent) {
		final Composite area = (Composite) super.createDialogArea(parent);
		setTitle("ProB Theory Mapping Files for Project " + project.getName());
		setMessage(defaultMessage());

		final SashForm sash = new SashForm(area, SWT.VERTICAL);
		sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

		final Composite top = new Composite(sash, SWT.NONE);
		top.setLayout(new GridLayout(1, false));
		createTheoryTable(top);
		overwriteButton = new Button(top, SWT.CHECK);
		overwriteButton
				.setText("Overwrite existing files: replace the chosen files by new ones with all operators and ProB's defaults");
		overwriteButton
				.setToolTipText("The previous contents stay in the file's local history (Compare With / Replace With > Local History)");
		overwriteButton.addListener(SWT.Selection, event -> {
			overwrite = overwriteButton.getSelection();
			// files that cannot be overwritten any more are not chosen
			for (Entry e : entries)
				if (!choosable(e))
					theories.setChecked(e, false);
			theories.refresh();
			setMessage(overwrite ? "Checked existing files will be replaced: the lines you added or changed in them are lost."
					: defaultMessage(), overwrite ? IMessageProvider.WARNING : IMessageProvider.NONE);
			updateButtons();
		});

		final Composite bottom = new Composite(sash, SWT.NONE);
		bottom.setLayout(new GridLayout(1, false));
		operatorsLabel = new Label(bottom, SWT.WRAP);
		operatorsLabel.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true,
				false));
		createOperatorTable(bottom);
		sash.setWeights(new int[] { 45, 55 });

		// all files that would change are chosen
		for (Entry e : entries)
			theories.setChecked(e, e.needsWork());
		if (!entries.isEmpty())
			theories.setSelection(new org.eclipse.jface.viewers.StructuredSelection(
					entries.get(0)));
		showOperators(entries.isEmpty() ? null : entries.get(0));
		return area;
	}

	private String defaultMessage() {
		return "The theories used by " + project.getName()
				+ " with axiomatic operators or types. ProB reads T.ptm in the project of theory T."
				+ " Choose the files to create or to extend with the operators they do not map yet.";
	}

	private void createTheoryTable(final Composite parent) {
		theories = CheckboxTableViewer.newCheckList(parent, SWT.BORDER
				| SWT.FULL_SELECTION | SWT.SINGLE);
		theories.getTable().setHeaderVisible(true);
		theories.getTable().setLinesVisible(true);
		theories.getTable().setLayoutData(
				new GridData(SWT.FILL, SWT.FILL, true, true));
		theories.setContentProvider(ArrayContentProvider.getInstance());

		column(theories, "Theory", 150, e -> ((Entry) e).theory.name);
		column(theories, "Theory Project", 130,
				e -> ((Entry) e).theory.project.getName());
		column(theories, "Axiomatic Operators", 140, e -> {
			final Entry entry = (Entry) e;
			final int n = entry.theory.operators.size();
			return n + (entry.exists && entry.readError == null ? ", "
					+ (n - entry.missing.size()) + " mapped" : "");
		});
		column(theories, "Mapping File", 150, e -> {
			final Entry entry = (Entry) e;
			return entry.file.getName()
					+ (entry.exists ? "" : " (does not exist)");
		});
		column(theories, "Action", 220, e -> action((Entry) e, overwrite));

		theories.setInput(entries);
		// files without anything to do cannot be chosen
		theories.addCheckStateListener(event -> {
			final Entry entry = (Entry) event.getElement();
			if (event.getChecked() && !choosable(entry)) {
				theories.setChecked(entry, false);
				setMessage(entry.file.getName()
						+ (entry.readError != null ? " has errors"
								: " already maps all operators")
						+ ": choose \"Overwrite existing files\" to replace it by a new file.",
						IMessageProvider.WARNING);
			}
			updateButtons();
		});
		theories.addSelectionChangedListener(event -> showOperators(selected()));
		theories.addDoubleClickListener(event -> {
			final Entry entry = selected();
			if (entry != null && entry.exists) {
				openFile(entry);
			}
		});
	}

	private static String action(final Entry entry, final boolean overwrite) {
		if (overwrite && entry.exists)
			return "Overwrite, with " + entry.theory.operators.size()
					+ (entry.theory.operators.size() == 1 ? " operator"
							: " operators");
		if (entry.readError != null)
			return "None: the file has errors";
		if (!entry.exists)
			return "Create, with " + entry.theory.operators.size()
					+ (entry.theory.operators.size() == 1 ? " operator"
							: " operators");
		if (entry.missing.isEmpty())
			return "None: maps all operators";
		return "Add " + entry.missing.size()
				+ (entry.missing.size() == 1 ? " operator" : " operators");
	}

	private void createOperatorTable(final Composite parent) {
		operators = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION);
		operators.getTable().setHeaderVisible(true);
		operators.getTable().setLinesVisible(true);
		operators.getTable().setLayoutData(
				new GridData(SWT.FILL, SWT.FILL, true, true));
		operators.setContentProvider(ArrayContentProvider.getInstance());
		column(operators, "Operator", 140,
				o -> ((AxiomaticOperator) o).name);
		column(operators, "Arguments", 220, o -> arguments((AxiomaticOperator) o));
		column(operators, "In the File", 100, o -> {
			final Entry entry = selected();
			if (entry == null || !entry.exists)
				return "";
			if (entry.readError != null)
				return "?";
			return entry.mapped.contains(((AxiomaticOperator) o).name) ? "mapped"
					: "missing";
		});
		column(operators, "ProB Default", 260, o -> defaultText((AxiomaticOperator) o));
	}

	private static String arguments(final AxiomaticOperator op) {
		if (op.type && op.arguments.isEmpty())
			return "(axiomatic type)";
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < op.arguments.size(); i++) {
			if (i > 0)
				sb.append(", ");
			sb.append(op.arguments.get(i));
			if (i < op.argumentTypes.size())
				sb.append(" ∈ ").append(op.argumentTypes.get(i));
		}
		return op.type ? "type (" + sb + ")" : sb.toString();
	}

	private String defaultText(final AxiomaticOperator op) {
		if (template == null || !template.knowsTargets())
			return "unknown (probcli cannot tell)";
		final Default d = template.defaultFor(op);
		return d == null ? "none: needs a line (TODO in the file)" : d.tag
				+ " (used without a line)";
	}

	private void showOperators(final Entry entry) {
		if (entry == null) {
			operatorsLabel.setText("");
			operators.setInput(Collections.emptyList());
		} else {
			operatorsLabel.setText(entry.readError != null ? entry.file
					.getFullPath() + " cannot be read: " + entry.readError
					: "Axiomatic operators and types of " + entry.theory.name
							+ (entry.exists ? ", and whether "
									+ entry.file.getName() + " maps them"
									: "") + ":");
			operatorsLabel.setForeground(entry.readError != null ? red()
					: null);
			operators.setInput(entry.theory.operators);
		}
		operatorsLabel.getParent().layout();
		updateButtons();
	}

	private Color red() {
		return getShell().getDisplay().getSystemColor(SWT.COLOR_RED);
	}

	private Entry selected() {
		final Object first = ((IStructuredSelection) theories.getSelection())
				.getFirstElement();
		return first instanceof Entry ? (Entry) first : null;
	}

	private interface Text {
		String of(Object element);
	}

	private void column(final TableViewer viewer, final String title,
			final int width, final Text text) {
		final TableViewerColumn column = new TableViewerColumn(viewer,
				SWT.NONE);
		column.getColumn().setText(title);
		column.getColumn().setWidth(width);
		column.getColumn().setResizable(true);
		column.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(final Object element) {
				return text.of(element);
			}

			@Override
			public Color getForeground(final Object element) {
				if (element instanceof Entry) {
					final Entry entry = (Entry) element;
					if (entry.readError != null)
						return red();
					if (!choosable(entry))
						return getShell().getDisplay().getSystemColor(
								SWT.COLOR_DARK_GRAY);
				}
				return null;
			}
		});
	}

	@Override
	protected void createButtonsForButtonBar(final Composite parent) {
		createButton(parent, OPEN_ID, "Open File", false);
		createButton(parent, IDialogConstants.OK_ID, "Create / Extend Files",
				true);
		createButton(parent, IDialogConstants.CANCEL_ID,
				IDialogConstants.CANCEL_LABEL, false);
		updateButtons();
	}

	private void updateButtons() {
		final Button ok = getButton(IDialogConstants.OK_ID);
		if (ok != null)
			ok.setEnabled(theories != null
					&& theories.getCheckedElements().length > 0);
		final Button open = getButton(OPEN_ID);
		if (open != null) {
			final Entry entry = theories == null ? null : selected();
			open.setEnabled(entry != null && entry.exists);
			open.setToolTipText(entry == null || !entry.exists ? null
					: "Close this dialog and open " + entry.file.getFullPath());
		}
	}

	@Override
	protected void buttonPressed(final int buttonId) {
		if (buttonId == OPEN_ID) {
			final Entry entry = selected();
			if (entry != null && entry.exists)
				openFile(entry);
			return;
		}
		super.buttonPressed(buttonId);
	}

	/** closes the dialog (it is modal) and opens the file */
	private void openFile(final Entry entry) {
		setReturnCode(CANCEL);
		close();
		CreateTheoryMappingFiles.open(Collections.singletonList(entry.file));
	}

	@Override
	protected void okPressed() {
		chosen.clear();
		for (Object o : theories.getCheckedElements())
			chosen.add((Entry) o);
		super.okPressed();
	}
}
