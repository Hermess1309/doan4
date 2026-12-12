package vn.edu.p2p.desktop.view.screens;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.InputMethodListener;
import java.awt.event.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.DocumentFilter;
import vn.edu.p2p.core.ChatSnapshot;
import vn.edu.p2p.desktop.adapter.CoreApiAdapter;
import vn.edu.p2p.desktop.model.SessionViewModel;
import vn.edu.p2p.desktop.util.ThemeManager;

/** Coalesced snapshots avoid posting an EDT event per incoming frame or ACK. */
public final class ChatPanel extends JPanel {
    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final String HINT = "Enter để gửi  ·  Shift + Enter để xuống dòng";
    private final Supplier<CoreApiAdapter> backend;
    private final LongConsumer unread;
    private final Timer timer = new Timer(150, e -> refresh());
    private final JLabel progress = new JLabel();
    private final JLabel peer = new JLabel();
    private final JLabel empty = new JLabel("", JLabel.CENTER);
    private final JLabel hint = new JLabel(HINT);
    private final JButton connect = new JButton("Thiết bị & Mạng");
    private final JButton send = new JButton("Gửi");
    private final JButton latest = new JButton("↓ Tin mới");
    private final JTextArea input = new JTextArea(3, 18);
    private final JPanel rows = new JPanel();
    private final JScrollPane scroll = new JScrollPane(rows);
    private final LinkedHashMap<UUID, Bubble> bubbles = new LinkedHashMap<>();
    private SessionViewModel session = SessionViewModel.createDisconnected();
    private ChatSnapshot previous;
    private long read;
    private boolean composing;
    private boolean active;
    private boolean negotiated;
    private boolean stopped;

    public ChatPanel(Supplier<CoreApiAdapter> backend, LongConsumer unread, Runnable devices) {
        super(new BorderLayout(8, 10));
        this.backend = backend;
        this.unread = unread;
        setBorder(BorderFactory.createEmptyBorder(8, 20, 12, 20));
        empty.setName("chatNotice");
        peer.putClientProperty("html.disable", Boolean.TRUE);
        var header = new JPanel(new BorderLayout());
        header.add(peer);
        header.add(progress, BorderLayout.SOUTH);
        header.add(connect, BorderLayout.EAST);
        connect.addActionListener(e -> devices.run());
        add(header, BorderLayout.NORTH);
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        scroll.setName("chatHistory");
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(22);
        scroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                // A scrollbar changes the available width, which may wrap every row again.
                boolean follow = atBottom();
                for (Bubble bubble : bubbles.values()) {
                    bubble.fit();
                }
                rows.revalidate();
                scroll.validate();
                if (follow) {
                    bottom();
                }
            }
        });
        var center = new JPanel(new BorderLayout());
        center.add(empty, BorderLayout.NORTH);
        center.add(scroll);
        add(center);
        var composer = new JPanel(new BorderLayout(10, 5));
        input.setName("chatInput");
        input.setWrapStyleWord(true);
        input.setLineWrap(true);
        input.putClientProperty("JTextField.placeholderText", "Nhập tin nhắn");
        send.setName("chatSend");
        send.putClientProperty("JButton.buttonType", "default");
        composer.add(new JScrollPane(input));
        composer.add(send, BorderLayout.EAST);
        var footer = new JPanel(new BorderLayout());
        footer.add(hint);
        footer.add(latest, BorderLayout.EAST);
        composer.add(footer, BorderLayout.SOUTH);
        add(composer, BorderLayout.SOUTH);
        latest.addActionListener(e -> bottom());
        latest.setVisible(false);
        send.addActionListener(e -> submit());
        input.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"), DefaultEditorKit.insertBreakAction);
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "chat-submit");
        input.getActionMap().put("chat-submit", new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                submit();
            }
        });
        input.addInputMethodListener(new InputMethodListener() {
            public void caretPositionChanged(InputMethodEvent e) {}
            public void inputMethodTextChanged(InputMethodEvent e) {
                var text = e.getText();
                composing = text != null && text.getEndIndex() - text.getBeginIndex() > e.getCommittedCharacterCount();
                validateDraft();
            }
        });
        ((AbstractDocument) input.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String text, javax.swing.text.AttributeSet a)
                    throws BadLocationException {
                replace(fb, offset, 0, text, a);
            }

            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, javax.swing.text.AttributeSet a)
                    throws BadLocationException {
                if (text == null || text.length() <= 16384 - fb.getDocument().getLength() + length) {
                    super.replace(fb, offset, length, text, a);
                } else {
                    hint.setText("Nội dung quá dài. Giới hạn 16 KiB.");
                }
            }
        });
        input.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { validateDraft(); }
            public void removeUpdate(DocumentEvent e) { validateDraft(); }
            public void changedUpdate(DocumentEvent e) { validateDraft(); }
        });
        refresh();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (!stopped) {
            timer.start();
        }
    }

    @Override
    public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    public void shutdown() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::shutdown);
            return;
        }
        stopped = true;
        timer.stop();
        session(SessionViewModel.createDisconnected());
    }

    public void session(SessionViewModel next) {
        if (!Objects.equals(session.sessionId(), next.sessionId())
                || session.sessionGeneration() != next.sessionGeneration() || !next.isReadyToTransfer()) {
            if (session.sessionGeneration() != next.sessionGeneration()) {
                progress.setText("");
            }
            input.setText("");
            composing = false;
            read = 0;
            negotiated = false;
            previous = null;
            latest.setVisible(false);
        }
        // An unverified session and a verified file-only peer share the same empty snapshot.
        // The status copy must still change when the TLS state changes.
        previous = null;
        session = next;
        refresh();
    }

    public void transfer(vn.edu.p2p.desktop.model.TransferViewModel value) {
        progress.setText(switch (value.state()) {
            case TRANSFERRING -> "Đang truyền tệp   ·   " + value.getFormattedSizeProgress()
                    + "   ·   " + value.getProgressPercentage() + "%";
            case COMPLETED -> "Truyền tệp hoàn tất   ·   Đã kiểm tra SHA-256";
            default -> "";
        });
    }

    private void validateDraft() {
        String text = input.getText();
        boolean oversized = text.getBytes(StandardCharsets.UTF_8).length > 16384;
        boolean visible = text.codePoints().anyMatch(c -> !Character.isWhitespace(c)
                && !Character.isSpaceChar(c) && Character.getType(c) != Character.FORMAT);
        send.setEnabled(active && !composing && !oversized && visible);
        hint.setText(oversized ? "Tin nhắn vượt quá 16 KiB UTF-8." : HINT);
    }

    private void submit() {
        var api = backend.get();
        if (!send.isEnabled() || composing || api == null || stopped) {
            return;
        }
        if (api.sendChat(session, input.getText())) {
            input.setText("");
            input.requestFocusInWindow();
        } else {
            hint.setText("Chưa gửi được. Kiểm tra nội dung, kết nối hoặc hàng đợi.");
        }
    }

    public void refresh() {
        var api = backend.get();
        var view = !stopped && session.isReadyToTransfer() && api != null
                ? api.chatSnapshot(session) : ChatSnapshot.UNAVAILABLE;
        if (isShowing() || !view.available()) {
            read = view.received();
        }
        unread.accept(Math.max(0, view.received() - read));
        if (previous == view) {
            return;
        }
        previous = view;
        active = view.available();
        negotiated |= active;
        input.setEnabled(active);
        connect.setVisible(!active);
        input.setEditable(active);
        validateDraft();
        if (!active) {
            peer.setText(negotiated ? "Phiên đã đóng" : "Trò chuyện bảo mật");
            empty.setText(negotiated ? "Hãy kết nối lại để bắt đầu phiên mới."
                    : session.isReadyToTransfer() ? "Phiên bản của đối tác không hỗ trợ trò chuyện."
                    : "Chưa có kết nối an toàn. Hãy kết nối với thiết bị để bắt đầu trò chuyện.");
            empty.setVisible(true);
            rows.removeAll();
            bubbles.clear();
            input.setText("");
            latest.setVisible(false);
        } else {
            String route = session.isRelay() ? session.remoteAddress() : "Direct LAN   ·   " + session.remoteAddress();
            peer.setText(route
                    + "   ·   TLS 1.3   ·   Đã xác minh vân tay");
            empty.setText("Tin nhắn được mã hóa đầu cuối và chỉ lưu trong phiên này.");
            empty.setVisible(view.entries().isEmpty());
            render(view);
        }
        revalidate();
        repaint();
    }

    private void render(ChatSnapshot snapshot) {
        boolean follow = atBottom();
        var keep = new java.util.HashSet<UUID>();
        boolean added = false;
        for (var entry : snapshot.entries()) {
            keep.add(entry.id());
            var bubble = bubbles.get(entry.id());
            if (bubble == null) {
                bubble = new Bubble(entry);
                bubbles.put(entry.id(), bubble);
                rows.add(bubble);
                added = true;
            }
            bubble.status(entry);
        }
        bubbles.entrySet().removeIf(item -> {
            if (keep.contains(item.getKey())) {
                return false;
            }
            rows.remove(item.getValue());
            return true;
        });
        if (added) {
            latest.setVisible(!follow);
            rows.revalidate();
            scroll.validate();
            if (follow) {
                bottom();
            }
        }
    }

    private boolean atBottom() {
        var bar = scroll.getVerticalScrollBar();
        return bubbles.isEmpty() || bar.getMaximum() - bar.getVisibleAmount() - bar.getValue() < 28;
    }

    private void bottom() {
        var bar = scroll.getVerticalScrollBar();
        bar.setValue(bar.getMaximum());
        latest.setVisible(false);
    }

    private final class Bubble extends JPanel {
        private final JTextArea text = new JTextArea();
        private final JLabel meta = new JLabel();
        private final boolean mine;
        private ChatSnapshot.Status last;
        private final JPanel card;

        Bubble(ChatSnapshot.Entry entry) {
            super(new FlowLayout(entry.status() == ChatSnapshot.Status.RECEIVED
                    ? FlowLayout.LEFT : FlowLayout.RIGHT, 12, 5));
            mine = entry.status() != ChatSnapshot.Status.RECEIVED;
            card = new JPanel(new BorderLayout(0, 4)) {
                @Override
                protected void paintComponent(java.awt.Graphics g) {
                    boolean dark = ThemeManager.isDark();
                    g.setColor(mine ? new Color(dark ? 0x254D72 : 0xD9ECFF)
                            : new Color(dark ? 0x494F55 : 0xE7EAEE));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 18, 18);
                    super.paintComponent(g);
                }
            };
            card.setOpaque(false);
            card.setBorder(BorderFactory.createEmptyBorder(9, 14, 9, 14));
            text.setEditable(false);
            text.setOpaque(false);
            text.setLineWrap(true);
            text.setWrapStyleWord(true);
            // An incoming caret update must never scroll the outer conversation viewport.
            ((javax.swing.text.DefaultCaret) text.getCaret())
                    .setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
            text.setText(entry.text());
            text.setFont(new java.awt.Font("Dialog", java.awt.Font.PLAIN, 15));
            meta.setFont(meta.getFont().deriveFont(11f));
            card.add(text);
            card.add(meta, BorderLayout.SOUTH);
            add(card);
            fit();
        }

        void fit() {
            int limit = Math.max(170, Math.min(560, scroll.getViewport().getWidth() * 2 / 3));
            int natural = text.getText().lines().mapToInt(text.getFontMetrics(text.getFont())::stringWidth)
                    .max().orElse(0) + 16;
            int width = Math.min(limit, Math.max(170, natural));
            text.setPreferredSize(null);
            text.setSize(width, Short.MAX_VALUE);
            text.setPreferredSize(new Dimension(width, text.getPreferredSize().height));
            int height = card.getPreferredSize().height + 10;
            setPreferredSize(new Dimension(1, height));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        }

        void status(ChatSnapshot.Entry entry) {
            if (last == entry.status()) {
                return;
            }
            last = entry.status();
            String label = switch (entry.status()) {
                case PENDING -> "Đang gửi";
                case SENT -> "Đã gửi";
                case DELIVERED -> "Đã nhận";
                case FAILED -> "Gửi thất bại";
                case RECEIVED -> "Đối tác";
            };
            meta.setText(CLOCK.format(entry.time()) + "   ·   " + label);
        }
    }
}
