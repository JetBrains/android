/*
 * Copyright (C) 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.lint.common;

import com.android.annotations.NonNull;
import com.android.ide.common.blame.SourcePosition;
import com.android.utils.PositionXmlParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.XmlRecursiveElementVisitor;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.xml.XmlAttribute;
import com.intellij.psi.xml.XmlAttributeValue;
import com.intellij.psi.xml.XmlComment;
import com.intellij.psi.xml.XmlDocument;
import com.intellij.psi.xml.XmlElement;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.psi.xml.XmlText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.w3c.dom.Attr;
import org.w3c.dom.CDATASection;
import org.w3c.dom.Comment;
import org.w3c.dom.DOMConfiguration;
import org.w3c.dom.DOMException;
import org.w3c.dom.DOMImplementation;
import org.w3c.dom.Document;
import org.w3c.dom.DocumentFragment;
import org.w3c.dom.DocumentType;
import org.w3c.dom.Element;
import org.w3c.dom.EntityReference;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.ProcessingInstruction;
import org.w3c.dom.Text;
import org.w3c.dom.TypeInfo;
import org.w3c.dom.UserDataHandler;

/**
 * Converter which takes a PSI hierarchy for an XML file or document, and
 * creates a corresponding W3C DOM tree. It attempts to delegate as much
 * as possible to the original PSI tree. Note also that the {@link #getTextRange(Node)}}
 * method allows us to look up source offsets for the DOM nodes (which plain XML
 * DOM parsers do not).
 * <p>
 * NOTE: The tree may not be semantically equivalent to the XML PSI structure; this
 * converter only attempts to make the DOM correct as far as Lint cares (meaning that it
 * only worries about the details Lint cares about; currently this means it only wraps elements,
 * text and comment nodes.)
 */
public class DomPsiConverter {
  private DomPsiConverter() {
  }

  /**
   * Converts the given {@link XmlFile} to a read-only DOM tree.
   * <p>
   * The returned tree is cached on the {@link XmlFile} and reused until the PSI changes.
   *
   * @param xmlFile the file to be converted
   * @return a corresponding W3C DOM tree
   */
  @Nullable
  public static Document convert(@NotNull XmlFile xmlFile) {
    try {
      return CachedValuesManager.getCachedValue(xmlFile, () -> {
        XmlDocument xmlDocument = xmlFile.getDocument();
        var document = xmlDocument != null ? convert(xmlDocument, xmlFile) : null;
        return CachedValueProvider.Result.create(document, xmlFile);
      });
    }
    catch (ProcessCanceledException e) {
      // Ignore: common occurrence, e.g. we're running lint as part of an editor background
      // and while lint is running the user switches files: the inspections framework will
      // then cancel the process from within the PSI machinery (which asks the progress manager
      // periodically whether the operation is cancelled) and we find ourselves here
      return null;
    }
    catch (Exception e) {
      String path = xmlFile.getName();
      VirtualFile virtualFile = xmlFile.getVirtualFile();
      if (virtualFile != null) {
        path = virtualFile.getPath();
      }
      throw new RuntimeException("Could not convert file " + path, e);
    }
  }

  /**
   * Convert the given {@link XmlDocument} to a DOM tree
   *
   *
   * @param document the document to be converted
   * @param xmlFile the underlying PSI file
   * @return a corresponding W3C DOM tree
   */
  @NotNull
  private static Document convert(@NotNull XmlDocument document, @NotNull XmlFile xmlFile) {
    return new DomDocument(document, xmlFile);
  }

  @Nullable
  static DomNode findNodeAt(Node node, int offset) {
    if (node instanceof Document) {
      // Not modelled as a DomNode
      node = ((Document)node).getDocumentElement();
      if (node == null) {
        return null;
      }
    }
    assert node instanceof DomNode;
    return findNodeAt((DomNode)node, offset);
  }

  @Nullable
  static DomNode findNodeAt(@NonNull DomNode element, int offset) {
    TextRange range = element.getTextRange();
    if (range == null) {
      return null;
    }
    if (!range.containsOffset(offset)) {
      return null;
    }

    DomNode node = element;
    while (true) {
      ProgressManager.checkCanceled();
      DomNodeList children = node.getChildNodes();
      int count = children.getLength();
      if (count == 0) {
        if (node instanceof DomElement && node.getAttributes() instanceof DomNamedNodeMap attributes) {
          for (DomNode attribute : attributes.getItems()) {
            if (attribute.getTextRange().containsOffset(offset)) return attribute;
          }
        }

        return node;
      }

      // The children are sorted by offset and don't overlap, so binary search for
      // the last child which starts at or before the offset. (When the offset is on
      // the boundary between two siblings this picks the later sibling, which both
      // ranges contain since TextRange#containsOffset includes the end offset.)
      int candidate = -1;
      {
        int low = 0;
        int high = count - 1;
        while (low <= high) {
          int mid = (low + high) >>> 1;
          if (children.item(mid).getTextRange().getStartOffset() <= offset) {
            candidate = mid;
            low = mid + 1;
          }
          else {
            high = mid - 1;
          }
        }
      }

      if (candidate == -1 || !children.item(candidate).getTextRange().containsOffset(offset)) {
        // The offset is not inside any of the modeled children; e.g. it points into
        // the open or close tag markup of the element itself
        return node;
      }
      node = children.item(candidate);
    }
  }

  /**
   * Gets the {@link TextRange} for a {@link Node} created with this converter
   */
  @NotNull
  public static TextRange getTextRange(@NotNull Node node) {
    if (!(node instanceof DomNode)) {
      SourcePosition position = PositionXmlParser.getPosition(node);
      return position != SourcePosition.UNKNOWN ?
             new TextRange(position.getStartOffset(), position.getEndOffset()) : new TextRange(0, 0);
    }

    DomNode domNode = (DomNode)node;
    return domNode.getTextRange();
  }

  /** Trims the whitespace from the given node range (which must correspond to the full range of the node) */
  public static TextRange trim(@NonNull Node node, TextRange range) {
    if (node.getNodeType() == Node.TEXT_NODE && node instanceof DomText) {
      String text = ((DomNode)node).myElement.getText();
      if (text != null) {
        for (int i = 0; i < text.length(); i++) {
          if (!Character.isWhitespace(text.charAt(i))) {
            if (i > 0) {
              int j = text.length() - 1;
              while (j > i) {
                if (!Character.isWhitespace(text.charAt(j))) {
                  break;
                }
                j--;
              }
              return TextRange.create(range.getStartOffset() + i, range.getEndOffset() - (text.length() - 1 - j));
            }
            break;
          }
        }
      }
    }

    return range;
  }

  /**
   * Gets the {@link TextRange} for a {@link Node} created with this converter
   */
  @NotNull
  public static TextRange getTextNameRange(@NotNull Node node) {
    if (!(node instanceof DomNode)) {
      TextRange range = getTextRange(node);

      // If element, limit to just the name tag
      if (node.getNodeType() == Node.ELEMENT_NODE) {
        String tag = node.getNodeName();
        int start = range.getStartOffset() + 1;
        return new TextRange(start, start + tag.length());
      } else if (node.getNodeType() == Node.ATTRIBUTE_NODE) {
        String name = node.getNodeName();
        int start = range.getStartOffset();
        return new TextRange(start, start + name.length());
      }
      return range;
    }

    DomNode domNode = (DomNode)node;
    XmlElement element = domNode.myElement;

    // For elements and attributes, don't highlight the entire element range; instead, just
    // highlight the element name
    if (node.getNodeType() == Node.ELEMENT_NODE && element instanceof XmlTag) {
      String tag = node.getNodeName();
      int index = element.getText().indexOf(tag);
      if (index != -1) {
        TextRange textRange = element.getTextRange();
        int start = textRange.getStartOffset() + index;
        return new TextRange(start, start + tag.length());
      }
    }
    else if (node.getNodeType() == Node.ATTRIBUTE_NODE && element instanceof XmlAttribute) {
      XmlElement nameElement = ((XmlAttribute)element).getNameElement();
      if (nameElement != null) {
        return nameElement.getTextRange();
      }
    }

    return element.getTextRange();
  }

  /**
   * Gets the {@link TextRange} for the value region of a {@link Node} created with this converter
   */
  @NotNull
  public static TextRange getTextValueRange(@NotNull Node node) {
    if (!(node instanceof DomNode)) {
      TextRange range = getTextRange(node);
      if (node.getNodeType() == Node.ATTRIBUTE_NODE) {
        String name = node.getNodeValue();
        int end = range.getEndOffset() - 1;
        int start = end - name.length();
        if (start >= range.getStartOffset()) {
          return new TextRange(start, end);
        }
      }
      return range;
    }

    DomNode domNode = (DomNode)node;
    XmlElement element = domNode.myElement;
    TextRange textRange = element.getTextRange();

    // For attributes, don't highlight the entire element range; instead, just
    // highlight the value range
    if (node.getNodeType() == Node.ATTRIBUTE_NODE && element instanceof XmlAttribute) {
      XmlAttributeValue valueElement = ((XmlAttribute)element).getValueElement();
      if (valueElement != null) {
        return valueElement.getValueTextRange();
      }
    }

    return textRange;
  }

  @Nullable
  public static XmlElement getPsiElement(@NotNull Node node) {
    if (node instanceof DomNode) {
      DomNode domNode = (DomNode)node;
      return domNode.myElement;
    } else {
      return null;
    }
  }

  private static final DomNodeList EMPTY = new DomNodeList.Builder().build();

  @Nullable
  private static final NamedNodeMap EMPTY_ATTRIBUTES = new NamedNodeMap() {
    @Override
    public int getLength() {
      return 0;
    }

    @Nullable
    @Override
    public Node getNamedItem(String s) {
      return null;
    }

    @Nullable
    @Override
    public Node getNamedItemNS(String s, String s2) throws DOMException {
      return null;
    }

    @NotNull
    @Override
    public Node setNamedItem(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Node removeNamedItem(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Node item(int i) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Nullable
    @Override
    public Node setNamedItemNS(Node node) throws DOMException {
      return null;
    }

    @NotNull
    @Override
    public Node removeNamedItemNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }
  };

  public static final class DomNodeList implements NodeList {
    private final DomNode[] myChildren;
    DomNodeList(DomNode[] children) {
      myChildren = children;
    }

    @NotNull
    @Override
    public DomNode item(int i) {
      return myChildren[i];
    }

    @Override
    public int getLength() {
      return myChildren.length;
    }

    static class Builder {
      private final List<DomNode> myChildren = new ArrayList<>();

      void add(@NotNull DomNode node, boolean updateSiblings) {
        if (updateSiblings) {
          int size = myChildren.size();
          if (size > 0) {
            DomNode last = myChildren.get(size - 1);
            node.myPrevious = last;
            last.myNext = node;
          }
        }
        myChildren.add(node);
      }

      DomNodeList build() {
        return new DomNodeList(myChildren.toArray(new DomNode[0]));
      }
    }
  }

  private static class DomNamedNodeMap implements NamedNodeMap {
    @NotNull protected final Map<String, DomNode> myMap;
    @NotNull protected final Map<String, Map<String, DomNode>> myNsMap;
    @NotNull protected final List<DomNode> mItems;

    private DomNamedNodeMap(@NotNull DomElement element, @NotNull XmlAttribute[] attributes) {
      int count = attributes.length;
      int namespaceCount = 0;
      for (XmlAttribute attribute : attributes) {
        if (!attribute.getNamespace().isEmpty()) {
          namespaceCount++;
        }
      }
      myMap = new HashMap<>(count - namespaceCount);
      myNsMap = new HashMap<>(namespaceCount);
      mItems = new ArrayList<>(count);

      assert element.myOwner != null; // True for elements, not true for non-Element nodes
      for (XmlAttribute attribute : attributes) {
        DomAttr attr = new DomAttr(element.myOwner, element, attribute);
        mItems.add(attr);
        String namespace = attribute.getNamespace();
        if (!namespace.isEmpty()) {
          Map<String, DomNode> map = myNsMap.get(namespace);
          if (map == null) {
            map = new HashMap<>();
            myNsMap.put(namespace, map);
          }
          map.put(attribute.getLocalName(), attr);
        }
        else {
          myMap.put(attribute.getName(), attr);
        }
      }
    }

    @NotNull
    List<DomNode> getItems() {
      return mItems;
    }

    @Override
    public Node item(int i) {
      return mItems.get(i);
    }

    @Override
    public int getLength() {
      return mItems.size();
    }

    @Override
    public Node getNamedItem(@NotNull String s) {
      return myMap.get(s);
    }

    @Nullable
    @Override
    public Node getNamedItemNS(@NotNull String namespace, @NotNull String name) throws DOMException {
      Map<String, DomNode> map = myNsMap.get(namespace);
      if (map != null) {
        return map.get(name);
      }
      return null;
    }

    @NotNull
    @Override
    public Node setNamedItem(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node removeNamedItem(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node setNamedItemNS(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node removeNamedItemNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }
  }

  @SuppressWarnings({"UnusedParameters", "UnusedDeclaration"}) // Specifies methods shared by children
  public static abstract class DomNode implements Node {
    @Nullable protected final Document myOwner;
    @Nullable protected final DomNode myParent;
    @NotNull protected final XmlElement myElement;
    @Nullable protected DomNodeList myChildren; // lazily initialized, guarded by `this`
    @Nullable protected DomNode myNext;
    @Nullable protected DomNode myPrevious;
    @Nullable protected TextRange myRange;

    protected DomNode(@Nullable Document owner, @Nullable DomNode parent, @NotNull XmlElement element) {
      myOwner = owner;
      myParent = parent;
      myElement = element;
    }

    @Nullable
    @Override
    public Node getParentNode() {
      return myParent;
    }

    @NotNull
    @Override
    public synchronized DomNodeList getChildNodes() {
      if (myChildren == null) {
        PsiElement child = myElement.getFirstChild();
        if (child == null) {
          myChildren = EMPTY;
          return myChildren;
        }

        var list = new DomNodeList.Builder();
        // True except for in DomDocument, which has custom getChildNodes
        assert myOwner != null;

        // Track the child offsets ourselves in a single pass: asking each child for
        // its text range makes PSI walk all of the child's preceding siblings to
        // compute its start offset, which adds up to quadratic time in the number
        // of children and has caused multi-second UI freezes on large XML files.
        TextRange range = getTextRange();
        int offset = range != null ? range.getStartOffset() : 0;
        while (child != null) {
          ProgressManager.checkCanceled();
          int length = child.getTextLength();
          DomNode node =
            switch (child) {
              case XmlTag tag -> new DomElement(myOwner, this, tag);
              case XmlText text -> new DomText(myOwner, this, text);
              case XmlComment comment -> new DomComment(myOwner, this, comment);
              // Skipping other types for now; lint doesn't care about them.
              // TODO: Consider whether we need CDATA.
              default -> null;
            };
          if (node != null) {
            if (range != null) {
              node.myRange = new TextRange(offset, offset + length);
            }
            list.add(node, true);
          }
          offset += length;
          child = child.getNextSibling();
        }
        // Assigned only once fully populated; the loop above can be interrupted
        // by a ProcessCanceledException
        myChildren = list.build();
      }
      return myChildren;
    }

    @Nullable
    @Override
    public DomNode getFirstChild() {
      DomNodeList childNodes = getChildNodes();
      if (childNodes.getLength() > 0) {
        return childNodes.item(0);
      }
      return null;
    }

    @Nullable
    @Override
    public DomNode getLastChild() {
      DomNodeList childNodes = getChildNodes();
      if (childNodes.getLength() > 0) {
        return childNodes.item(childNodes.getLength() - 1);
      }
      return null;
    }

    @Nullable
    @Override
    public DomNode getPreviousSibling() {
      return myPrevious;
    }

    @Nullable
    @Override
    public DomNode getNextSibling() {
      return myNext;
    }

    @Nullable
    @Override
    public NamedNodeMap getAttributes() {
      throw new UnsupportedOperationException(); // Only supported on elements
    }

    @Nullable
    @Override
    public Document getOwnerDocument() {
      return myOwner;
    }

    @Override
    public void setNodeValue(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node insertBefore(Node node, Node node2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node replaceChild(Node node, Node node2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node removeChild(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node appendChild(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public boolean hasChildNodes() {
      return getChildNodes().getLength() > 0;
    }

    @NotNull
    @Override
    public Node cloneNode(boolean b) {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void normalize() {
    }

    @Override
    public boolean isSupported(String s, String s2) {
      return false;
    }

    @NotNull
    @Override
    public String getNamespaceURI() {
      throw new UnsupportedOperationException(); // Only supported on elements in lint
    }

    @NotNull
    @Override
    public String getPrefix() {
      throw new UnsupportedOperationException(); // Only supported on elements in lint
    }

    @Override
    public void setPrefix(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Nullable
    @Override
    public String getLocalName() {
      return null;
    }

    @Override
    public boolean hasAttributes() {
      return false;
    }

    @Nullable
    @Override
    public String getBaseURI() {
      return null;
    }

    @Override
    public short compareDocumentPosition(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setTextContent(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public boolean isSameNode(Node node) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public String lookupPrefix(String s) {
      XmlTag tag = PsiTreeUtil.getParentOfType(myElement, XmlTag.class, /*strict*/ false);
      return tag != null ? tag.getPrefixByNamespace(s) : null;
    }

    @Override
    public boolean isDefaultNamespace(String s) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public String lookupNamespaceURI(String s) {
      XmlTag tag = PsiTreeUtil.getParentOfType(myElement, XmlTag.class, /*strict*/ false);
      return tag != null ? tag.getNamespaceByPrefix(s) : null;
    }

    @Override
    public boolean isEqualNode(Node node) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Object getFeature(String s, String s2) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Object setUserData(String s, Object o, UserDataHandler userDataHandler) {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Nullable
    @Override
    public Object getUserData(String s) {
      throw new UnsupportedOperationException(); // Not supported
    }

    // From CharacterData

    @NotNull
    public String getData() throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public void setData(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public int getLength() {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    public String substringData(int i, int i2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public void appendData(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public void insertData(int i, String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public void deleteData(int i, int i2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public void replaceData(int i, int i2, String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    public TextRange getTextRange() {
      TextRange range = myRange;
      if (range == null) {
        // TextRange is immutable, so a benign race here at worst computes the
        // range twice
        myRange = range = myElement.getTextRange();
      }
      return range;
    }
  }

  private static class DomDocument extends DomNode implements Document {
    @NotNull private final XmlDocument myPsiDocument;
    private final XmlFile myFile;

    private DomDocument(@NotNull XmlDocument document, @NotNull XmlFile file) {
      super(null, null, document);
      myPsiDocument = document;
      myFile = file;
    }

    @Override
    public String lookupPrefix(String s) {
      Element docElement = getDocumentElement();
      return docElement != null ? docElement.lookupPrefix(s) : null;
    }

    @Override
    public String lookupNamespaceURI(String s) {
      Element docElement = getDocumentElement();
      return docElement != null ? docElement.lookupNamespaceURI(s) : null;
    }
    // From org.w3c.dom.Node:

    @Nullable
    @Override
    public String getNodeName() {
      return null;
    }

    @Nullable
    @Override
    public String getNodeValue() throws DOMException {
      return null;
    }

    @Override
    public short getNodeType() {
      return Node.DOCUMENT_NODE;
    }

    @NotNull
    @Override
    public synchronized DomNodeList getChildNodes() {
      if (myChildren == null) {
        var list = new DomNodeList.Builder();
        // Include siblings as well such as the root comment
        PsiElement element = myPsiDocument.getFirstChild();
        while (element != null) {
          switch (element) {
            case XmlTag tag -> list.add(new DomElement(this, this, tag), true);
            case XmlComment comment -> list.add(new DomComment(this, this, comment), true);
            case XmlText text ->
              // This is not valid XML but PSI may represent erroneous XML being edited
              list.add(new DomText(this, this, text), true);
            default -> { }
          }
          element = element.getNextSibling();
        }

        myChildren = list.build();
      }

      return myChildren;
    }

    @Nullable
    @Override
    public Object getUserData(String s) {
      if (s.equals(PsiFile.class.getName())) {
        return myFile;
      }
      return null;
    }

    @Override
    public String getTextContent() throws DOMException {
      return null;
    }

    // From org.w3c.dom.Document:

    @NotNull
    @Override
    public DocumentType getDoctype() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public DOMImplementation getImplementation() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Nullable
    @Override
    public Element getDocumentElement() {
      // Find the first element child (matching XmlDocument#getRootTag) from getChildNodes()
      // so we return the same DomElement instance.
      for (var child = getFirstChild(); child != null; child = child.getNextSibling()) {
        if (child instanceof DomElement element) return element;
      }
      return null;
    }

    @NotNull
    @Override
    public NodeList getElementsByTagName(String s) {
      Element root = getDocumentElement();
      if (root != null) {
        return root.getElementsByTagName(s);
      }
      return EMPTY;
    }

    @NotNull
    @Override
    public NodeList getElementsByTagNameNS(String s, String s2) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Element createElement(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public DocumentFragment createDocumentFragment() {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Text createTextNode(String s) {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Comment createComment(String s) {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public CDATASection createCDATASection(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public ProcessingInstruction createProcessingInstruction(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Attr createAttribute(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public EntityReference createEntityReference(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Node importNode(Node node, boolean b) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Element createElementNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Attr createAttributeNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Element getElementById(String s) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public String getInputEncoding() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public String getXmlEncoding() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public boolean getXmlStandalone() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setXmlStandalone(boolean b) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public String getXmlVersion() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setXmlVersion(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public boolean getStrictErrorChecking() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setStrictErrorChecking(boolean b) {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public String getDocumentURI() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setDocumentURI(String s) {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Node adoptNode(Node node) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public DOMConfiguration getDomConfig() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void normalizeDocument() {
    }

    @NotNull
    @Override
    public Node renameNode(Node node, String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }
  }

  private static class DomElement extends DomNode implements Element {
    private final XmlTag myTag;
    @Nullable private NamedNodeMap myAttributes;

    private static class NodeWithIndex {
      public Node node;
      public int nextNodeIndex;

      public NodeWithIndex(Node node) {
        this.node = node;
      }
    }

    private DomElement(@NotNull Document owner, @NotNull DomNode parent, @NotNull XmlTag tag) {
      super(owner, parent, tag);
      myTag = tag;
    }

    // From org.w3c.dom.Node:

    @NotNull
    @Override
    public String getNodeName() {
      return getTagName();
    }

    @Nullable
    @Override
    public String getNodeValue() throws DOMException {
      return null;
    }

    @Override
    public short getNodeType() {
      return Node.ELEMENT_NODE;
    }

    @NotNull
    @Override
    public String getPrefix() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myTag::getNamespacePrefix);
    }

    @NotNull
    @Override
    public String getNamespaceURI() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myTag::getNamespace);
    }

    @NotNull
    @Override
    public NamedNodeMap getAttributes() {
      return ApplicationManager.getApplication().runReadAction((Computable<NamedNodeMap>)() -> {
        synchronized (this) {
          if (myAttributes == null) {
            XmlAttribute[] attributes = myTag.getAttributes();
            myAttributes = attributes.length == 0 ? EMPTY_ATTRIBUTES : new DomNamedNodeMap(this, attributes);
          }
          return myAttributes;
        }
      });
    }

    @Override
    public String getTextContent() throws DOMException {
      // Common case: just one child text node; potentially, no need to allocate.
      PsiElement child = myElement.getFirstChild();
      if (child instanceof XmlText && child.getNextSibling() == null) {
        XmlText textChild = (XmlText) child;
        return textChild.getValue();
      }

      // Otherwise: concatenate child XmlText nodes.
      StringBuilder buffer = new StringBuilder();
      myElement.acceptChildren(new XmlRecursiveElementVisitor() {
        @Override
        public void visitXmlText(@NotNull XmlText text) {
          buffer.append(text.getValue());
        }
      });

      return buffer.toString();
    }

    // From org.w3c.dom.Element:

    @NotNull
    @Override
    public String getTagName() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myTag::getName);
    }

    @Nullable
    @Override
    public String getLocalName() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myTag::getLocalName);
    }

    @NotNull
    @Override
    public String getAttribute(@NotNull String name) {
      Node node = getAttributes().getNamedItem(name);
      if (node != null) {
        return node.getNodeValue();
      }
      return "";
    }

    @NotNull
    @Override
    public String getAttributeNS(@NotNull String namespace, @NotNull String name) throws DOMException {
      Node node = getAttributes().getNamedItemNS(namespace, name);
      if (node != null) {
        return node.getNodeValue();
      }
      return "";
    }

    @Nullable
    @Override
    public Attr getAttributeNodeNS(@NotNull String namespace, @NotNull String name) throws DOMException {
      Node node = getAttributes().getNamedItemNS(namespace, name);
      if (node != null) {
        return (Attr)node;
      }
      return null;
    }

    @Nullable
    @Override
    public Attr getAttributeNode(@NotNull String name) {
      Node node = getAttributes().getNamedItem(name);
      if (node != null) {
        return (Attr)node;
      }
      return null;
    }

    @Override
    public boolean hasAttribute(@NotNull String name) {
      return getAttributes().getNamedItem(name) != null;
    }

    @Override
    public boolean hasAttributeNS(@NotNull String namespace, @NotNull String name) throws DOMException {
      return getAttributes().getNamedItemNS(namespace, name) != null;
    }

    @NotNull
    @Override
    public NodeList getElementsByTagName(@NotNull String s) {
      if (getChildNodes().getLength() == 0) {
        return EMPTY;
      }

      // Depth-first pre-order traversal.
      var matches = new DomNodeList.Builder();
      List<NodeWithIndex> stack = new ArrayList<>();
      stack.add(new NodeWithIndex(this));

      while (true) {
        ProgressManager.checkCanceled();
        NodeWithIndex top = stack.get(stack.size() - 1);
        if (top.nextNodeIndex < top.node.getChildNodes().getLength()) {
          Node next = top.node.getChildNodes().item(top.nextNodeIndex++);
          if (s.equals(next.getNodeName())) {
            matches.add((DomNode)next, false);
          }
          stack.add(new NodeWithIndex(next));
        } else {
          stack.remove(stack.size() - 1);
          if (stack.isEmpty()) {
            break;
          }
        }
      }

      return matches.build();
    }

    @NotNull
    @Override
    public NodeList getElementsByTagNameNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Attr setAttributeNode(Attr attr) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Attr removeAttributeNode(Attr attr) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void setAttributeNS(String s, String s2, String s3) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void removeAttributeNS(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void setAttribute(String s, String s2) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void removeAttribute(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Attr setAttributeNodeNS(Attr attr) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public TypeInfo getSchemaTypeInfo() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public void setIdAttribute(String s, boolean b) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void setIdAttributeNS(String s, String s2, boolean b) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public void setIdAttributeNode(Attr attr, boolean b) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public String toString() {
      return "DomElement(" + myTag.getName() + " at " + myTag.getTextRange() + ")";
    }
  }

  private static class DomText extends DomNode implements Text {
    @NotNull private final XmlText myText;

    private DomText(@NotNull Document owner, @NotNull DomNode parent, @NotNull XmlText text) {
      super(owner, parent, text);
      myText = text;
    }

    // From org.w3c.dom.Node:

    @Nullable
    @Override
    public String getNodeName() {
      return null;
    }

    @NotNull
    @Override
    public String getNodeValue() throws DOMException {
      // myText::getText may return, for example, "some text and <![CDATA[more text]]>",
      // Using myText::getValue, we get just the text: "some text and more text".
      // Both of these are, in a sense, wrong; the real problem is that CDATA is not
      // currently supported as a node by DomPsiConverter. We continue to use myText::getText
      // because TypoDetector uses the result to get an offset into the XML file.
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myText::getText);
    }

    @Override
    public short getNodeType() {
      return Node.TEXT_NODE;
    }

    @Override
    public String getTextContent() throws DOMException {
      // This should just call getNodeValue(), but we can work around the fact that there are no CDATA nodes
      // by instead calling getValue, which will just get the text.
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myText::getValue);
    }

    // From org.w3c.dom.Text:

    @NotNull
    @Override
    public Text splitText(int i) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public boolean isElementContentWhitespace() {
      String s = myText.getText();
      for (int i = 0, n = s.length(); i < n; i++) {
        if (!Character.isWhitespace(s.charAt(i))) {
          return false;
        }
      }

      return true;
    }

    @Override
    public @NotNull String getData() throws DOMException {
      return getNodeValue();
    }

    @NotNull
    @Override
    public String getWholeText() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public Text replaceWholeText(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @Override
    public String toString() {
      return "DomText(" + getTextContent() + " at " + myElement.getTextRange() + ")";
    }
  }

  private static class DomComment extends DomNode implements Comment {
    @NotNull private final XmlComment myComment;

    private DomComment(@NotNull Document owner, @NotNull DomNode parent, @NotNull XmlComment comment) {
      super(owner, parent, comment);
      myComment = comment;
    }

    // From org.w3c.dom.Node:

    @Nullable
    @Override
    public String getNodeName() {
      return null;
    }

    @NotNull
    @Override
    public String getNodeValue() throws DOMException {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myComment::getCommentText);
    }

    @Override
    public short getNodeType() {
      return Node.COMMENT_NODE;
    }

    @NotNull
    @Override
    public String getTextContent() throws DOMException {
      return getNodeValue();
    }

    @Override
    public @NotNull String getData() throws DOMException {
      return getNodeValue();
    }
  }

  private static class DomAttr extends DomNode implements Attr {
    @NotNull private final DomElement myOwner;
    @NotNull private final XmlAttribute myAttribute;

    private DomAttr(@NotNull Document document, @NotNull DomElement owner, @NotNull XmlAttribute attribute) {
      super(document, null, attribute);
      myOwner = owner;
      myAttribute = attribute;
    }

    // From org.w3c.dom.Node:

    @NotNull
    @Override
    public String getNodeName() {
      return getName();
    }

    @NotNull
    @Override
    public String getNodeValue() throws DOMException {
      return getValue();
    }

    @Override
    public short getNodeType() {
      return Node.ATTRIBUTE_NODE;
    }

    @Override
    public String getTextContent() throws DOMException {
      return "";
    }

    // From org.w3c.dom.Attr:

    @NotNull
    @Override
    public String getName() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myAttribute::getName);
    }

    @Override
    public boolean getSpecified() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @NotNull
    @Override
    public String getValue() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)() -> {
        String value = myAttribute.getDisplayValue();
        return value == null ? "" : value;
      });
    }

    @NotNull
    @Override
    public String getLocalName() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myAttribute::getLocalName);
    }

    @NotNull
    @Override
    public String getPrefix() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myAttribute::getNamespacePrefix);
    }

    @NotNull
    @Override
    public String getNamespaceURI() {
      return ApplicationManager.getApplication().runReadAction((Computable<String>)myAttribute::getNamespace);
    }

    @Override
    public void setValue(String s) throws DOMException {
      throw new UnsupportedOperationException(); // Read-only bridge
    }

    @NotNull
    @Override
    public Element getOwnerElement() {
      return myOwner;
    }

    @NotNull
    @Override
    public TypeInfo getSchemaTypeInfo() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public boolean isId() {
      throw new UnsupportedOperationException(); // Not supported
    }

    @Override
    public String toString() {
      return "DomAttr(" + getName() + "=" + getValue() + " at " + myElement.getTextRange() + ")";
    }
  }
}
