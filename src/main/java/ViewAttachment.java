import bean.Attachment;
import dao.AttachmentDAO;
import util.DatabaseConnection;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.*;
import java.io.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

@WebServlet("/ViewAttachment")
public class ViewAttachment extends HttpServlet {
	private static final long serialVersionUID = 1L;
	private AttachmentDAO attachmentDAO;

	@Override
	public void init() {
		attachmentDAO = new AttachmentDAO();
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response)
			throws ServletException, IOException {

		// 1. Security Check
		HttpSession session = request.getSession(false);
		if (session == null || session.getAttribute("empid") == null) {
			response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Please login to view attachments.");
			return;
		}

		// 2. Resource Management
		// We open the connection here so we can close it after the stream is finished
		try (Connection conn = DatabaseConnection.getConnection()) {

			String idStr = request.getParameter("id");
			if (idStr == null || idStr.isBlank()) {
				response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Missing Leave ID");
				return;
			}

			int leaveId = Integer.parseInt(idStr);

			// 3. Authorization. Being logged in is not enough: the attachment may
			// only be read by an ADMIN, the employee who owns the leave request,
			// or the manager that employee reports to (USERS.MANAGERID).
			int sessionEmpId = Integer.parseInt(String.valueOf(session.getAttribute("empid")));
			String sessionRole = String.valueOf(session.getAttribute("role"));

			if (!"ADMIN".equalsIgnoreCase(sessionRole) && !mayRead(conn, leaveId, sessionEmpId, sessionRole)) {
				response.sendError(HttpServletResponse.SC_FORBIDDEN, "You are not allowed to view this attachment.");
				return;
			}

			// 4. Fetch Model from DAO
			Attachment attachment = attachmentDAO.getLatestAttachmentByLeaveId(leaveId, conn);

			if (attachment == null) {
				response.sendError(HttpServletResponse.SC_NOT_FOUND, "Attachment not found.");
				return;
			}

			// 5. Configure Response Headers
			String contentType = attachment.getContentType();
			if (contentType == null || contentType.isBlank()) {
				contentType = "application/octet-stream";
			}

			String fileName = attachment.getFileName();
			if (fileName == null || fileName.isBlank()) {
				fileName = "attachment";
			}

			response.setContentType(contentType);
			response.setHeader("X-Content-Type-Options", "nosniff");
			response.setHeader("Content-Disposition", "inline; filename=\"" + fileName.replace("\"", "") + "\"");

			// 6. Stream the Data directly to the Output Stream
			try (InputStream in = attachment.getDataStream(); OutputStream out = response.getOutputStream()) {

				byte[] buffer = new byte[8192];
				int bytesRead;
				while ((bytesRead = in.read(buffer)) != -1) {
					out.write(buffer, 0, bytesRead);
				}
				out.flush();
			}

		} catch (NumberFormatException e) {
			response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid ID format.");
		} catch (Exception e) {
			e.printStackTrace();
			if (!response.isCommitted()) {
				response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Error retrieving file.");
			}
		}
	}

	/**
	 * True when this session user may read the attachment for the given leave
	 * request: they own the request, or they are the manager of the employee who
	 * owns it.
	 */
	private boolean mayRead(Connection conn, int leaveId, int sessionEmpId, String sessionRole) throws Exception {
		String sql = "SELECT lr.EMPID AS OWNER_EMPID, u.MANAGERID AS OWNER_MANAGER " + "FROM LEAVE_REQUESTS lr "
				+ "JOIN USERS u ON u.EMPID = lr.EMPID " + "WHERE lr.LEAVE_ID = ?";

		try (PreparedStatement ps = conn.prepareStatement(sql)) {
			ps.setInt(1, leaveId);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return false;
				}
				if (rs.getInt("OWNER_EMPID") == sessionEmpId) {
					return true;
				}
				// Keep this immediately after the getInt above: wasNull() reports
				// on the most recent column read.
				int ownerManager = rs.getInt("OWNER_MANAGER");
				return "MANAGER".equalsIgnoreCase(sessionRole) && !rs.wasNull() && ownerManager == sessionEmpId;
			}
		}
	}
}