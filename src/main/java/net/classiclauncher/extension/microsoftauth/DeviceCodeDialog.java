package net.classiclauncher.extension.microsoftauth;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;

import javax.swing.*;

import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;

/**
 * A modeless Swing dialog that displays the Device Authorization Grant (RFC 8628) sign-in prompt to the user.
 *
 * <p>
 * Shows:
 * <ul>
 * <li>The verification URL (e.g. {@code https://microsoft.com/devicelogin})</li>
 * <li>The short user code to enter at that URL</li>
 * <li>Buttons to copy the code, open the browser, and cancel</li>
 * </ul>
 *
 * <p>
 * The dialog auto-closes when {@link #dispose()} is called externally (on auth success or error). It does not close
 * itself on success; callers are responsible for calling {@link #dispose()} from the EDT via
 * {@link SwingUtilities#invokeLater}.
 *
 * <p>
 * Must be created and shown on the Event Dispatch Thread.
 */
final class DeviceCodeDialog extends JDialog {

	private final String userCode;
	private final Runnable cancelAction;

	/**
	 * Creates the dialog.
	 *
	 * @param deviceCode
	 *            the device code response from Microsoft containing user code and URL
	 * @param cancelAction
	 *            called when the user cancels (via button or window-close); invoked on the EDT
	 */
	DeviceCodeDialog(MsaDeviceCode deviceCode, Runnable cancelAction) {
		super((Frame) null, "Sign in with Microsoft", false);
		this.userCode = deviceCode.getUserCode();
		this.cancelAction = cancelAction;
		initUi(deviceCode);
		pack();
		setMinimumSize(getSize());
		setLocationRelativeTo(null);
		setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
		addWindowListener(new WindowAdapter() {

			@Override
			public void windowClosing(WindowEvent e) {
				onCancel();
			}

		});
	}

	// ── UI construction ───────────────────────────────────────────────────────

	private void initUi(MsaDeviceCode deviceCode) {
		JPanel root = new JPanel();
		root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
		root.setBorder(BorderFactory.createEmptyBorder(22, 28, 18, 28));

		// ── Title ─────────────────────────────────────────────────────────────
		JLabel titleLabel = new JLabel("Sign in to your Microsoft account");
		titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 15f));
		titleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
		root.add(titleLabel);
		root.add(Box.createVerticalStrut(14));

		// ── Instruction ───────────────────────────────────────────────────────
		String instruction = "Visit the address below and enter the code shown to sign in:";
		JLabel instructionLabel = new JLabel(
				"<html><div style='text-align:center;width:310px'>" + escapeHtml(instruction) + "</div></html>");
		instructionLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
		root.add(instructionLabel);
		root.add(Box.createVerticalStrut(14));

		// ── Verification URL ──────────────────────────────────────────────────
		JLabel urlLabel = new JLabel(escapeHtml(deviceCode.getVerificationUri()));
		urlLabel.setFont(urlLabel.getFont().deriveFont(Font.BOLD, 13f));
		urlLabel.setForeground(new Color(0x1D4ED8));
		urlLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
		root.add(urlLabel);
		root.add(Box.createVerticalStrut(10));

		// ── User code ─────────────────────────────────────────────────────────
		JLabel codeLabel = new JLabel(deviceCode.getUserCode());
		codeLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, 30));
		codeLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
		root.add(codeLabel);
		root.add(Box.createVerticalStrut(18));

		// ── Buttons ───────────────────────────────────────────────────────────
		JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
		buttonPanel.setAlignmentX(Component.CENTER_ALIGNMENT);

		JButton copyButton = new JButton("Copy Code");
		JButton browserButton = new JButton("Open Browser");
		JButton cancelButton = new JButton("Cancel");

		copyButton.addActionListener(e -> copyCodeToClipboard(copyButton));
		browserButton.addActionListener(e -> openVerificationUri(deviceCode.getVerificationUri()));
		cancelButton.addActionListener(e -> onCancel());

		buttonPanel.add(copyButton);
		buttonPanel.add(browserButton);
		buttonPanel.add(cancelButton);
		root.add(buttonPanel);

		setContentPane(root);
	}

	// ── Actions ───────────────────────────────────────────────────────────────

	private void copyCodeToClipboard(JButton button) {
		Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(userCode), null);
		String original = button.getText();
		button.setText("Copied!");
		button.setEnabled(false);
		Timer timer = new Timer(1500, e -> {
			button.setText(original);
			button.setEnabled(true);
		});
		timer.setRepeats(false);
		timer.start();
	}

	private void openVerificationUri(String uri) {
		if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
			JOptionPane.showMessageDialog(this,
					"Cannot open the browser automatically.\n" + "Please navigate manually to:\n" + uri,
					"Browser Unavailable", JOptionPane.INFORMATION_MESSAGE);
			return;
		}
		try {
			Desktop.getDesktop().browse(new URI(uri));
		} catch (Exception ex) {
			JOptionPane.showMessageDialog(this,
					"Failed to open browser: " + ex.getMessage() + "\n" + "Please navigate manually to:\n" + uri,
					"Browser Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	private void onCancel() {
		cancelAction.run();
		dispose();
	}

	// ── Helpers ───────────────────────────────────────────────────────────────

	private static String escapeHtml(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

}
