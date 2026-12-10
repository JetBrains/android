// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.android.uipreview;

import static com.android.SdkConstants.ANDROIDX_PKG_PREFIX;
import static com.android.SdkConstants.ANDROID_PKG_PREFIX;
import static com.android.SdkConstants.ANDROID_SUPPORT_PKG_PREFIX;
import static com.android.SdkConstants.GOOGLE_SUPPORT_ARTIFACT_PREFIX;
import static com.android.tools.lint.checks.AnnotationDetectorKt.RESTRICT_TO_ANNOTATION;

import com.intellij.ide.util.PsiClassRenderingInfo;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.DumbModeBlockedFunctionality;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.presentation.java.SymbolPresentationUtil;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.ListSpeedSearch;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.list.TargetPopup;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StatusText;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseEvent;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.ListModel;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import org.jetbrains.android.util.AndroidBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

public class ChooseClassDialog extends DialogWrapper implements ListSelectionListener {

  private final JBList<ClassRow> myList = new JBList<>();
  private String myResultClassName;
  private final JBCheckBox myShowNonUserDefinedClassesCheckbox = new JBCheckBox("Show library classes");
  private final JBPanel<?> mainPanel = new JBPanel<>(new BorderLayout());
  private @NotNull List<ClassRow> myUserDefinedClasses = List.of();
  private @NotNull List<ClassRow> myNonUserDefinedClasses = List.of();

  private void populateClassList() {
    DefaultListModel<ClassRow> model = new DefaultListModel<>();

    model.addAll(myUserDefinedClasses);

    if (myShowNonUserDefinedClassesCheckbox.isSelected()) {
      model.addAll(myNonUserDefinedClasses);
    }

    myList.setModel(model);
  }

  private void setRows(@NotNull List<ClassRow> userDefinedClasses, @NotNull List<ClassRow> nonUserDefinedClasses) {
    myUserDefinedClasses = userDefinedClasses;
    myNonUserDefinedClasses = nonUserDefinedClasses;
    populateClassList();
  }

  @VisibleForTesting
  public ChooseClassDialog(Module module, String title, @NotNull List<ClassRow> userDefinedClasses, List<ClassRow> nonUserDefinedClasses) {
    this(module, title);
    setRows(userDefinedClasses, nonUserDefinedClasses);
  }

  @VisibleForTesting
  public ChooseClassDialog(@NotNull Module module, @NotNull String title) {
    super(module.getProject());

    new DoubleClickListener() {
      @Override
      public boolean onDoubleClick(@NotNull MouseEvent e) {
        if (myList.getSelectedValue() != null) {
          close(OK_EXIT_CODE);
          return true;
        }
        return false;
      }
    }.installOn(myList);

    JBScrollPane scrollPane = new JBScrollPane(myList, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                                               ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scrollPane.setPreferredSize(JBUI.size(900, 300));
    JBPanel<?> optionsPanel = new JBPanel<>(new FlowLayout(FlowLayout.LEFT));
    // By default, not showing library classes
    myShowNonUserDefinedClassesCheckbox.setSelected(false);
    optionsPanel.add(myShowNonUserDefinedClassesCheckbox);

    mainPanel.add(optionsPanel, BorderLayout.NORTH);  // Add checkbox to the top of mainPanel
    mainPanel.add(scrollPane, BorderLayout.CENTER);  // Add scroll pane to the center

    myShowNonUserDefinedClassesCheckbox.addActionListener(e -> populateClassList());

    myList.setCellRenderer(TargetPopup.createTargetPresentationRenderer(ClassRow::presentation));

    ListSelectionModel selectionModel = myList.getSelectionModel();
    selectionModel.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    selectionModel.addListSelectionListener(this);

    ListSpeedSearch<ClassRow> search = new ListSpeedSearch<>(myList, null, null) {
      @Override
      protected boolean isMatchingElement(Object element, String pattern) {
        ClassRow row = (ClassRow)element;
        return compare(row.name(), pattern) || compare(row.qualifiedName(), pattern);
      }
    };
    search.setupListeners();

    setTitle(title);
    setOKActionEnabled(false);

    init();
  }

  @VisibleForTesting
  @NotNull
  public Future<?> searchClasses(@NotNull Module module, @NotNull String title, @Nullable String currentValue, @NotNull String[] classes) {
    myList.setPaintBusy(true);
    myList.getEmptyText().setText(AndroidBundle.message("choose.class.dialog.searching.text", title));
    return ReadAction.nonBlocking(() -> createRows(module, classes))
      .inSmartMode(module.getProject())
      .expireWith(getDisposable())
      .finishOnUiThread(ModalityState.any(), partitionedRows -> {
        List<ClassRow> userDefinedClasses = partitionedRows.get(true);
        List<ClassRow> nonUserDefinedClasses = partitionedRows.get(false);
        myList.setPaintBusy(false);
        myList.getEmptyText().setText(userDefinedClasses.isEmpty() && nonUserDefinedClasses.isEmpty()
                                      ? AndroidBundle.message("choose.class.dialog.empty.text", title)
                                      : StatusText.getDefaultEmptyText());
        setRows(userDefinedClasses, nonUserDefinedClasses);
        if (currentValue != null) {
          setSelectedClass(currentValue);
        }
      })
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private void setSelectedClass(@NotNull String className) {
    ListModel<ClassRow> model = myList.getModel();
    for (int index = 0; index < model.getSize(); index++) {
      if (className.equals(model.getElementAt(index).qualifiedName())) {
        myList.setSelectedIndex(index);
        return;
      }
    }
  }

  @NotNull
  private static Collection<PsiClass> findPublicAndUnrestrictedClasses(@NotNull Module module,
                                                                       @NotNull String[] classes) {
    Collection<PsiClass> collection = new ArrayList<>(classes.length);
    Predicate<PsiClass> filter = ChooseClassDialog.getIsPublicAndUnrestrictedFilter();

    for (String className : classes) {
      for (PsiClass psiClass : findInheritors(module, className)) {
        if (!filter.test(psiClass)) {
          continue;
        }

        collection.add(psiClass);
      }
    }

    Collator collator = Collator.getInstance(Locale.US);

    return collection.stream()
      .sorted((psiClass1, psiClass2) -> collator.compare(SymbolPresentationUtil.getSymbolPresentableText(psiClass1),
                                                         SymbolPresentationUtil.getSymbolPresentableText(psiClass2)))
      .toList();
  }

  private static Collection<PsiClass> findInheritors(Module module, String name) {
    PsiClass base = findClass(module, name);
    if (base != null) {
      GlobalSearchScope scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module, false);
      return ClassInheritorsSearch.search(base, scope, true).findAll();
    }
    return Collections.emptyList();
  }

  @Nullable
  private static PsiClass findClass(Module module, @Nullable String name) {
    if (name == null) {
      return null;
    }
    Project project = module.getProject();
    return JavaPsiFacade.getInstance(project).findClass(name, GlobalSearchScope.allScope(project));
  }

  /**
   * Partitions the public and unrestricted classes by {@link #getIsUserDefinedClassesFilter()}.
   */
  private static @NotNull Map<Boolean, List<ClassRow>> createRows(@NotNull Module module, @NotNull String[] classes) {
    return findPublicAndUnrestrictedClasses(module, classes).stream()
      .collect(Collectors.partitioningBy(getIsUserDefinedClassesFilter(), Collectors.mapping(ClassRow::create, Collectors.toList())));
  }

  /**
   * Open a dialog if indices are available, otherwise show an error message.
   * The dialog searches for the classes in the background.
   *
   * @return class name if user has selected one, null otherwise
   */
  @Nullable
  public static String openDialog(@NotNull Module module,
                                  @NotNull String title,
                                  @Nullable String currentValue,
                                  @NotNull String... classes) {
    final Project project = module.getProject();
    final DumbService dumbService = DumbService.getInstance(project);
    if (dumbService.isDumb()) {
      // Variable "title" contains a string like "Views", "Fragments".
      dumbService.showDumbModeNotificationForFunctionality(String.format("%1$s are not available while indices are updating.", title),
                                                           DumbModeBlockedFunctionality.Android);
      return null;
    }

    ChooseClassDialog dialog = new ChooseClassDialog(module, title);
    dialog.searchClasses(module, title, currentValue, classes);
    return dialog.showAndGet() ? dialog.getClassName() : null;
  }

  /**
   * Returns a {@link PsiClass} filter that is true if the class is public and does not have a
   * "RestrictTo" annotation which limits the use of the class to a smaller non public scope.
   */
  @NotNull
  public static Predicate<PsiClass> getIsPublicAndUnrestrictedFilter() {
    return psiClass -> {
      PsiModifierList modifiers = psiClass.getModifierList();
      if (modifiers == null) {
        return false;
      }
      if (!modifiers.hasModifierProperty(PsiModifier.PUBLIC)) {
        return false;
      }
      for (PsiAnnotation annotation : modifiers.getAnnotations()) {
        if (RESTRICT_TO_ANNOTATION.isEquals(annotation.getQualifiedName())) {
          return false;
        }
      }
      return true;
    };
  }

  @NotNull
  static Predicate<PsiClass> getIsUserDefinedClassesFilter() {
    Predicate<String> filter = qualifiedName -> !qualifiedName.startsWith(ANDROID_PKG_PREFIX) &&
                              !qualifiedName.startsWith(ANDROID_SUPPORT_PKG_PREFIX) &&
                              !qualifiedName.startsWith(ANDROIDX_PKG_PREFIX) &&
                              !qualifiedName.startsWith(GOOGLE_SUPPORT_ARTIFACT_PREFIX);
    return psiClass -> {
      String qualifiedName = psiClass.getQualifiedName();
      if (qualifiedName == null) {
        return false;
      }
      return filter.test(qualifiedName);
    };
  }

  @Override
  public JComponent getPreferredFocusedComponent() {
    return myList;
  }

  @VisibleForTesting
  @Override
  public JComponent createCenterPanel() {
    return mainPanel;
  }

  private String getClassName() {
    return myResultClassName;
  }

  @Override
  public void valueChanged(ListSelectionEvent e) {
    ClassRow row = myList.getSelectedValue();
    setOKActionEnabled(row != null);
    myResultClassName = row == null ? null : row.qualifiedName();
  }

  /**
   * Holds the data of a list row. The dialog computes it in the background, so that the list does not read PSI.
   */
  @VisibleForTesting
  public record ClassRow(@NotNull String name, @NotNull String qualifiedName, @NotNull TargetPresentation presentation) {
    public static @NotNull ClassRow create(@NotNull PsiClass psiClass) {
      return new ClassRow(StringUtil.notNullize(psiClass.getName()),
                          StringUtil.notNullize(psiClass.getQualifiedName()),
                          PsiElementRenderingInfo.targetPresentation(psiClass, PsiClassRenderingInfo.INSTANCE));
    }
  }
}
