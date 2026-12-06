import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * College Student Registration and Attendance Website built with Java's built-in HTTP server.
 * No external libraries are required. Student and attendance records are stored persistently
 * in students.csv and attendance.csv in the directory from which the application is started.
 */
public class StudentRegistration {
    private static final int PORT = Integer.getInteger("student.registration.port", 8080);
    private static final Path DATA_FILE = Path.of("students.csv");
    private static final Path ATTENDANCE_FILE = Path.of("attendance.csv");
    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter ATTENDANCE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a", Locale.ENGLISH);
    private static final Object LOCK = new Object();
    private static final List<Student> STUDENTS = new ArrayList<>();
    private static final List<AttendanceRecord> ATTENDANCE = new ArrayList<>();

    private record Student(
            String name,
            String registerNumber,
            String department,
            String year,
            String email,
            String phone,
            String gender,
            String address,
            String registeredAt) { }

    private record AttendanceRecord(
            String registerNumber,
            String date,
            String status,
            String markedAt) { }

    public static void main(String[] args) throws IOException {
        synchronized (LOCK) {
            loadStudents();
            loadAttendance();
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        server.createContext("/", StudentRegistration::showHomePage);
        server.createContext("/register", StudentRegistration::registerStudent);
        server.createContext("/edit", StudentRegistration::editStudent);
        server.createContext("/delete", StudentRegistration::deleteStudent);
        server.createContext("/attendance", StudentRegistration::saveAttendanceHandler);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();

        System.out.println("Student Registration Website is running.");
        System.out.println("Open http://localhost:" + PORT + " in your browser.");
        System.out.println("Student data file: " + DATA_FILE.toAbsolutePath());
        System.out.println("Attendance data file: " + ATTENDANCE_FILE.toAbsolutePath());
    }

    private static void showHomePage(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> query = parseForm(exchange.getRequestURI().getRawQuery());
        String search = clean(query.get("q"));
        String message = clean(query.get("message"));
        LocalDate selectedDate = parseDateOrDefault(clean(query.get("date")), LocalDate.now());
        String selectedDateStr = selectedDate.toString();

        List<Student> visibleStudents = new ArrayList<>();
        Map<String, Student> studentLookup = new HashMap<>();
        Map<String, AttendanceRecord> selectedDateAttendance = new HashMap<>();
        Map<String, int[]> perStudentStats = new HashMap<>();
        List<AttendanceRecord> recentAttendance = new ArrayList<>();

        int totalStudents;
        int totalMarkedRecords;
        int totalPresentRecords = 0;
        int presentSelected = 0;
        int absentSelected = 0;

        synchronized (LOCK) {
            totalStudents = STUDENTS.size();
            String lowerSearch = search.toLowerCase(Locale.ROOT);
            for (Student student : STUDENTS) {
                studentLookup.put(student.registerNumber().toLowerCase(Locale.ROOT), student);
                String searchable = (student.name() + " " + student.registerNumber() + " "
                        + student.department()).toLowerCase(Locale.ROOT);
                if (lowerSearch.isEmpty() || searchable.contains(lowerSearch)) {
                    visibleStudents.add(student);
                }
            }

            totalMarkedRecords = ATTENDANCE.size();
            for (AttendanceRecord record : ATTENDANCE) {
                String regKey = record.registerNumber().toLowerCase(Locale.ROOT);
                boolean isPresent = "Present".equalsIgnoreCase(record.status());
                if (isPresent) {
                    totalPresentRecords++;
                }

                int[] counts = perStudentStats.computeIfAbsent(regKey, k -> new int[2]);
                counts[1]++;
                if (isPresent) {
                    counts[0]++;
                }

                if (selectedDateStr.equals(record.date())) {
                    selectedDateAttendance.put(regKey, record);
                    if (isPresent) {
                        presentSelected++;
                    } else if ("Absent".equalsIgnoreCase(record.status())) {
                        absentSelected++;
                    }
                }
            }

            int logStart = Math.max(0, ATTENDANCE.size() - 50);
            for (int i = ATTENDANCE.size() - 1; i >= logStart; i--) {
                recentAttendance.add(ATTENDANCE.get(i));
            }
        }

        double overallPct = totalMarkedRecords == 0
                ? 0.0
                : (totalPresentRecords * 100.0) / totalMarkedRecords;
        String attendancePctText = String.format(Locale.ENGLISH, "%.1f%%", overallPct);
        String attendanceSubText = totalMarkedRecords == 0
                ? "No attendance recorded yet"
                : totalPresentRecords + " present of " + totalMarkedRecords + " entries";

        StringBuilder studentRows = new StringBuilder();
        StringBuilder attendanceRows = new StringBuilder();
        int rowIndex = 0;

        for (Student student : visibleStudents) {
            String regKey = student.registerNumber().toLowerCase(Locale.ROOT);
            int[] counts = perStudentStats.get(regKey);
            String studentAttBadge;
            if (counts == null || counts[1] == 0) {
                studentAttBadge = "<span class=\"badge neutral\">No records</span>";
            } else {
                double pct = (counts[0] * 100.0) / counts[1];
                String pctClass = pct >= 75.0 ? "present" : (pct >= 50.0 ? "warn" : "absent");
                studentAttBadge = String.format(
                        Locale.ENGLISH,
                        "<span class=\"badge %s\">%.0f%% (%d/%d)</span>",
                        pctClass, pct, counts[0], counts[1]);
            }

            studentRows.append("<tr>")
                    .append("<td><strong>").append(escapeHtml(student.name())).append("</strong>")
                    .append(buildMetaLine(student))
                    .append("</td>")
                    .append("<td><span class=\"mono\">").append(escapeHtml(student.registerNumber())).append("</span></td>")
                    .append("<td>").append(escapeHtml(student.department())).append("</td>")
                    .append("<td>").append(escapeHtml(fallbackDash(student.year()))).append("</td>")
                    .append("<td>").append(escapeHtml(fallbackDash(student.email()))).append("</td>")
                    .append("<td>").append(escapeHtml(fallbackDash(student.phone()))).append("</td>")
                    .append("<td>").append(studentAttBadge).append("</td>")
                    .append("<td>").append(escapeHtml(student.registeredAt())).append("</td>")
                    .append("<td class=\"actions-cell\">")
                    .append("<button type=\"button\" class=\"edit-button\" onclick=\"openEditModal(this)\"")
                    .append(" data-name=\"").append(escapeHtml(student.name())).append("\"")
                    .append(" data-reg=\"").append(escapeHtml(student.registerNumber())).append("\"")
                    .append(" data-dept=\"").append(escapeHtml(student.department())).append("\"")
                    .append(" data-year=\"").append(escapeHtml(student.year())).append("\"")
                    .append(" data-email=\"").append(escapeHtml(student.email())).append("\"")
                    .append(" data-phone=\"").append(escapeHtml(student.phone())).append("\"")
                    .append(" data-gender=\"").append(escapeHtml(student.gender())).append("\"")
                    .append(" data-address=\"").append(escapeHtml(student.address())).append("\">Edit</button>")
                    .append("<form class=\"inline-form\" method=\"post\" action=\"/delete\" ")
                    .append("onsubmit=\"return confirm('Delete this student and their attendance records?')\">")
                    .append("<input type=\"hidden\" name=\"registerNumber\" value=\"")
                    .append(escapeHtml(student.registerNumber())).append("\">")
                    .append("<input type=\"hidden\" name=\"q\" value=\"").append(escapeHtml(search)).append("\">")
                    .append("<input type=\"hidden\" name=\"date\" value=\"").append(escapeHtml(selectedDateStr)).append("\">")
                    .append("<button class=\"delete-button\" type=\"submit\">Delete</button>")
                    .append("</form></td></tr>");

            AttendanceRecord dayRecord = selectedDateAttendance.get(regKey);
            boolean isPresentChecked = dayRecord != null && "Present".equalsIgnoreCase(dayRecord.status());
            boolean isAbsentChecked = dayRecord != null && "Absent".equalsIgnoreCase(dayRecord.status());
            String dayStatusBadge;
            String markedAtText;
            if (isPresentChecked) {
                dayStatusBadge = "<span class=\"badge present\">Present</span>";
                markedAtText = escapeHtml(dayRecord.markedAt());
            } else if (isAbsentChecked) {
                dayStatusBadge = "<span class=\"badge absent\">Absent</span>";
                markedAtText = escapeHtml(dayRecord.markedAt());
            } else {
                dayStatusBadge = "<span class=\"badge neutral\">Not Marked</span>";
                markedAtText = "—";
            }

            attendanceRows.append("<tr>")
                    .append("<td><strong>").append(escapeHtml(student.name())).append("</strong></td>")
                    .append("<td><span class=\"mono\">").append(escapeHtml(student.registerNumber())).append("</span>")
                    .append("<input type=\"hidden\" name=\"reg_").append(rowIndex).append("\" value=\"")
                    .append(escapeHtml(student.registerNumber())).append("\"></td>")
                    .append("<td>").append(escapeHtml(student.department())).append("</td>")
                    .append("<td><div class=\"att-options\">")
                    .append("<label class=\"att-pill present-pill\">")
                    .append("<input type=\"radio\" name=\"status_").append(rowIndex).append("\" value=\"Present\"")
                    .append(isPresentChecked ? " checked" : "")
                    .append("><span>Present</span></label>")
                    .append("<label class=\"att-pill absent-pill\">")
                    .append("<input type=\"radio\" name=\"status_").append(rowIndex).append("\" value=\"Absent\"")
                    .append(isAbsentChecked ? " checked" : "")
                    .append("><span>Absent</span></label>")
                    .append("</div></td>")
                    .append("<td>").append(dayStatusBadge).append("</td>")
                    .append("<td>").append(markedAtText).append("</td>")
                    .append("</tr>");
            rowIndex++;
        }

        if (visibleStudents.isEmpty()) {
            studentRows.append("<tr><td colspan=\"9\" class=\"empty\">No students found. Add a student using the registration form.</td></tr>");
            attendanceRows.append("<tr><td colspan=\"6\" class=\"empty\">No students available to mark attendance.</td></tr>");
        }

        StringBuilder logRows = new StringBuilder();
        for (AttendanceRecord record : recentAttendance) {
            Student matched = studentLookup.get(record.registerNumber().toLowerCase(Locale.ROOT));
            String studentName = matched != null ? matched.name() : record.registerNumber();
            boolean isPresent = "Present".equalsIgnoreCase(record.status());
            String badge = isPresent
                    ? "<span class=\"badge present\">Present</span>"
                    : "<span class=\"badge absent\">Absent</span>";

            logRows.append("<tr>")
                    .append("<td>").append(escapeHtml(record.date())).append("</td>")
                    .append("<td><strong>").append(escapeHtml(studentName)).append("</strong></td>")
                    .append("<td><span class=\"mono\">").append(escapeHtml(record.registerNumber())).append("</span></td>")
                    .append("<td>").append(badge).append("</td>")
                    .append("<td>").append(escapeHtml(record.markedAt())).append("</td>")
                    .append("</tr>");
        }
        if (recentAttendance.isEmpty()) {
            logRows.append("<tr><td colspan=\"5\" class=\"empty\">No attendance records saved yet.</td></tr>");
        }

        String notice = buildNotice(message);
        String clearSearchLink = search.isEmpty()
                ? ""
                : "<a class=\"clear-link\" href=\"/?date=" + encodeUrl(selectedDateStr) + "\">Clear</a>";
        String filterNote = search.isEmpty()
                ? "Showing all " + visibleStudents.size() + " student(s)."
                : "Filtered by \"" + escapeHtml(search) + "\" — showing " + visibleStudents.size() + " of " + totalStudents + " student(s).";

        String page = """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>College Student Registration &amp; Attendance</title>
                  <style>
                    :root {
                      color-scheme: light;
                      --ink: #0f172a;
                      --muted: #64748b;
                      --line: #e2e8f0;
                      --bg: #f1f5f9;
                      --blue: #2563eb;
                      --blue-dark: #1d4ed8;
                      --green-bg: #dcfce7;
                      --green-ink: #166534;
                      --red-bg: #fee2e2;
                      --red-ink: #991b1b;
                      --warn-bg: #fef3c7;
                      --warn-ink: #92400e;
                    }
                    * { box-sizing: border-box; }
                    html { scroll-behavior: smooth; }
                    body { margin: 0; font-family: "Segoe UI", Arial, Helvetica, sans-serif; background: var(--bg); color: var(--ink); }
                    header {
                      background: linear-gradient(135deg, #0f172a 0%, #1e3a8a 55%, #2563eb 100%);
                      color: white;
                      padding: 24px max(20px, calc((100% - 1260px)/2));
                      box-shadow: 0 4px 20px rgba(15, 23, 42, 0.15);
                    }
                    .header-inner {
                      display: flex;
                      flex-wrap: wrap;
                      align-items: center;
                      justify-content: space-between;
                      gap: 16px;
                    }
                    header h1 { margin: 0 0 6px; font-size: 27px; letter-spacing: -0.02em; }
                    header p { margin: 0; color: #dbeafe; font-size: 14px; }
                    .header-nav { display: flex; flex-wrap: wrap; gap: 8px; }
                    .nav-pill {
                      color: white;
                      background: rgba(255, 255, 255, 0.14);
                      border: 1px solid rgba(255, 255, 255, 0.24);
                      border-radius: 999px;
                      padding: 7px 14px;
                      font-size: 13px;
                      font-weight: 600;
                      text-decoration: none;
                      transition: background 0.15s ease;
                    }
                    .nav-pill:hover { background: rgba(255, 255, 255, 0.26); }
                    main { max-width: 1260px; margin: 24px auto; padding: 0 20px 48px; }
                    .stats {
                      display: grid;
                      grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
                      gap: 14px;
                      margin-bottom: 20px;
                    }
                    .stat, .panel {
                      background: white;
                      border: 1px solid var(--line);
                      border-radius: 14px;
                      box-shadow: 0 4px 16px rgba(15, 23, 42, 0.04);
                    }
                    .stat { padding: 18px 20px; }
                    .stat span { display: block; color: var(--muted); font-size: 13px; font-weight: 600; margin-bottom: 6px; }
                    .stat strong { display: block; font-size: 28px; color: var(--ink); line-height: 1.15; }
                    .stat small { display: block; margin-top: 6px; font-size: 12px; color: var(--muted); }
                    .layout {
                      display: grid;
                      grid-template-columns: minmax(300px, 0.82fr) minmax(0, 1.85fr);
                      gap: 18px;
                      align-items: start;
                      margin-bottom: 20px;
                    }
                    .panel { padding: 20px 22px; min-width: 0; }
                    .panel-head {
                      display: flex;
                      flex-wrap: wrap;
                      justify-content: space-between;
                      align-items: center;
                      gap: 12px;
                      margin-bottom: 14px;
                    }
                    h2 { font-size: 18px; margin: 0; }
                    .panel > h2 { margin-bottom: 14px; }
                    .subtext { color: var(--muted); font-size: 13px; margin: 4px 0 0; }
                    label { display: block; font-size: 13px; font-weight: 600; margin: 11px 0 5px; color: #334155; }
                    input, select, textarea {
                      width: 100%;
                      border: 1px solid #cbd5e1;
                      border-radius: 8px;
                      padding: 9px 11px;
                      font: inherit;
                      font-size: 14px;
                      background: white;
                      color: var(--ink);
                    }
                    input:focus, select:focus, textarea:focus {
                      outline: 2px solid #bfdbfe;
                      border-color: var(--blue);
                    }
                    textarea { min-height: 66px; resize: vertical; }
                    .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
                    button, .clear-link {
                      border: 0;
                      border-radius: 8px;
                      padding: 9px 14px;
                      font-family: inherit;
                      font-size: 13px;
                      font-weight: 600;
                      cursor: pointer;
                      text-decoration: none;
                      display: inline-flex;
                      align-items: center;
                      justify-content: center;
                      gap: 6px;
                      transition: background 0.15s ease, transform 0.05s ease;
                    }
                    button:active { transform: translateY(1px); }
                    .primary { width: 100%; margin-top: 16px; padding: 11px 16px; color: white; background: var(--blue); font-size: 14px; }
                    .primary:hover { background: var(--blue-dark); }
                    .save-att-btn { color: white; background: var(--blue); padding: 10px 18px; font-size: 14px; }
                    .save-att-btn:hover { background: var(--blue-dark); }
                    .toolbar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; align-items: center; }
                    .toolbar input[type="text"], .toolbar input:not([type]), .toolbar input[type="search"] { flex: 1; min-width: 190px; }
                    .toolbar input[type="date"] { width: auto; min-width: 155px; }
                    .search-button { color: white; background: #1e293b; }
                    .search-button:hover { background: #0f172a; }
                    .secondary-btn { color: #1e293b; background: #e2e8f0; }
                    .secondary-btn:hover { background: #cbd5e1; }
                    .clear-link { color: #334155; background: #e2e8f0; }
                    .clear-link:hover { background: #cbd5e1; }
                    .table-wrap { overflow-x: auto; border: 1px solid var(--line); border-radius: 10px; }
                    table { width: 100%; border-collapse: collapse; font-size: 13px; }
                    th, td { text-align: left; padding: 11px 12px; border-bottom: 1px solid var(--line); vertical-align: middle; }
                    tbody tr:last-child td { border-bottom: 0; }
                    tbody tr:hover { background: #f8fafc; }
                    th { color: #475569; font-size: 12px; font-weight: 700; text-transform: uppercase; letter-spacing: 0.03em; background: #f8fafc; white-space: nowrap; }
                    .mono { font-family: Consolas, "Courier New", monospace; font-size: 12.5px; background: #f1f5f9; padding: 2px 6px; border-radius: 5px; }
                    .meta-sub { display: block; font-size: 11.5px; color: var(--muted); margin-top: 2px; max-width: 240px; white-space: normal; }
                    .actions-cell { white-space: nowrap; }
                    .inline-form { display: inline; margin: 0; }
                    .edit-button { color: #1d4ed8; background: #eff6ff; padding: 6px 10px; margin-right: 4px; }
                    .edit-button:hover { background: #dbeafe; }
                    .delete-button { color: #b91c1c; background: #fef2f2; padding: 6px 10px; }
                    .delete-button:hover { background: #fee2e2; }
                    .badge { display: inline-block; padding: 3px 9px; border-radius: 999px; font-size: 12px; font-weight: 600; white-space: nowrap; }
                    .badge.present { background: var(--green-bg); color: var(--green-ink); }
                    .badge.absent { background: var(--red-bg); color: var(--red-ink); }
                    .badge.warn { background: var(--warn-bg); color: var(--warn-ink); }
                    .badge.neutral { background: #f1f5f9; color: #475569; }
                    .att-options { display: inline-flex; gap: 8px; flex-wrap: nowrap; }
                    .att-pill {
                      display: inline-flex;
                      align-items: center;
                      gap: 5px;
                      margin: 0;
                      padding: 5px 10px;
                      border: 1px solid #cbd5e1;
                      border-radius: 8px;
                      font-size: 12.5px;
                      font-weight: 600;
                      cursor: pointer;
                      background: white;
                    }
                    .att-pill input { width: auto; margin: 0; accent-color: var(--blue); }
                    .present-pill:has(input:checked) { background: var(--green-bg); border-color: #86efac; color: var(--green-ink); }
                    .absent-pill:has(input:checked) { background: var(--red-bg); border-color: #fca5a5; color: var(--red-ink); }
                    .att-footer { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 12px; margin-top: 14px; }
                    .empty { text-align: center; color: var(--muted); padding: 26px 12px; }
                    .notice { padding: 12px 15px; border-radius: 10px; margin-bottom: 16px; font-size: 14px; font-weight: 500; border: 1px solid transparent; }
                    .success { color: #166534; background: #dcfce7; border-color: #bbf7d0; }
                    .error { color: #991b1b; background: #fee2e2; border-color: #fecaca; }
                    .hint { color: var(--muted); font-size: 12px; margin-top: 11px; line-height: 1.5; }
                    .section-gap { margin-bottom: 20px; }
                    .about-lead { color: #334155; font-size: 14px; line-height: 1.65; margin: 0 0 16px; }
                    .about-grid {
                      display: grid;
                      grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
                      gap: 14px;
                      margin-bottom: 16px;
                    }
                    .about-card {
                      background: #f8fafc;
                      border: 1px solid var(--line);
                      border-radius: 12px;
                      padding: 15px 17px;
                    }
                    .about-card h3 { margin: 0 0 6px; font-size: 15px; color: var(--ink); }
                    .about-card p { margin: 0; font-size: 13px; color: #475569; line-height: 1.55; }
                    .about-footer {
                      display: flex;
                      flex-wrap: wrap;
                      justify-content: space-between;
                      align-items: center;
                      gap: 10px;
                      padding-top: 12px;
                      border-top: 1px solid var(--line);
                      font-size: 12.5px;
                      color: var(--muted);
                    }
                    .modal-backdrop {
                      display: none;
                      position: fixed;
                      inset: 0;
                      background: rgba(15, 23, 42, 0.55);
                      backdrop-filter: blur(2px);
                      z-index: 1000;
                      padding: 20px;
                      align-items: center;
                      justify-content: center;
                      overflow-y: auto;
                    }
                    .modal-backdrop.open { display: flex; }
                    .modal-card {
                      background: white;
                      width: 100%;
                      max-width: 540px;
                      max-height: calc(100vh - 32px);
                      overflow-y: auto;
                      border-radius: 14px;
                      padding: 22px 24px;
                      box-shadow: 0 20px 45px rgba(15, 23, 42, 0.25);
                    }
                    .modal-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; }
                    .modal-close { background: #f1f5f9; color: #334155; padding: 6px 10px; }
                    .modal-actions { display: flex; justify-content: flex-end; gap: 10px; margin-top: 18px; }
                    @media (max-width: 960px) {
                      .layout { grid-template-columns: minmax(0, 1fr); }
                    }
                    @media (max-width: 600px) {
                      header h1 { font-size: 22px; }
                      .grid-2 { grid-template-columns: minmax(0, 1fr); }
                    }
                  </style>
                </head>
                <body id="top">
                  <header>
                    <div class="header-inner">
                      <div>
                        <h1>College Student Registration &amp; Attendance</h1>
                        <p>Register students, manage records, and track attendance persistently in one place.</p>
                      </div>
                      <nav class="header-nav" aria-label="Section navigation">
                        <a class="nav-pill" href="#register-section">Register</a>
                        <a class="nav-pill" href="#students-section">Students</a>
                        <a class="nav-pill" href="#attendance-section">Attendance</a>
                        <a class="nav-pill" href="#about-us">About Us</a>
                      </nav>
                    </div>
                  </header>
                  <main>
                    __NOTICE__
                    <section class="stats">
                      <div class="stat">
                        <span>Total Registered Students</span>
                        <strong>__TOTAL_STUDENTS__</strong>
                        <small>Stored in students.csv</small>
                      </div>
                      <div class="stat">
                        <span>Overall Attendance</span>
                        <strong>__ATTENDANCE_PCT__</strong>
                        <small>__ATTENDANCE_SUB__</small>
                      </div>
                      <div class="stat">
                        <span>Present on __SELECTED_DATE__</span>
                        <strong>__PRESENT_SELECTED__</strong>
                        <small>Out of __TOTAL_STUDENTS__ registered student(s)</small>
                      </div>
                      <div class="stat">
                        <span>Absent on __SELECTED_DATE__</span>
                        <strong>__ABSENT_SELECTED__</strong>
                        <small>Saved with date &amp; time</small>
                      </div>
                    </section>

                    <section class="layout">
                      <div class="panel" id="register-section">
                        <h2>Register a Student</h2>
                        <form method="post" action="/register">
                          <label for="name">Student name *</label>
                          <input id="name" name="name" required maxlength="100" placeholder="Enter full name">

                          <div class="grid-2">
                            <div>
                              <label for="registerNumber">Register number *</label>
                              <input id="registerNumber" name="registerNumber" required maxlength="40" placeholder="e.g. CSD2026001">
                            </div>
                            <div>
                              <label for="department">Department *</label>
                              <input id="department" name="department" required maxlength="80" placeholder="e.g. CSE">
                            </div>
                          </div>

                          <div class="grid-2">
                            <div>
                              <label for="year">Year of study</label>
                              <select id="year" name="year">
                                <option value="">Select year</option>
                                <option>First Year</option>
                                <option>Second Year</option>
                                <option>Third Year</option>
                                <option>Fourth Year</option>
                              </select>
                            </div>
                            <div>
                              <label for="gender">Gender</label>
                              <select id="gender" name="gender">
                                <option value="">Select gender</option>
                                <option>Female</option>
                                <option>Male</option>
                                <option>Prefer not to say</option>
                              </select>
                            </div>
                          </div>

                          <div class="grid-2">
                            <div>
                              <label for="email">Email address</label>
                              <input id="email" name="email" type="email" maxlength="120" placeholder="student@example.com">
                            </div>
                            <div>
                              <label for="phone">Phone number</label>
                              <input id="phone" name="phone" type="tel" maxlength="25" placeholder="Enter phone number">
                            </div>
                          </div>

                          <label for="address">Address</label>
                          <textarea id="address" name="address" maxlength="300" placeholder="Enter address"></textarea>
                          <input type="hidden" name="q" value="__SEARCH__">
                          <input type="hidden" name="date" value="__SELECTED_DATE__">
                          <button class="primary" type="submit">Register Student</button>
                        </form>
                        <p class="hint">Fields marked with * are required. Student and attendance records are saved locally in students.csv and attendance.csv.</p>
                      </div>

                      <div class="panel" id="students-section">
                        <div class="panel-head">
                          <div>
                            <h2>Registered Students</h2>
                            <p class="subtext">__FILTER_NOTE__</p>
                          </div>
                        </div>
                        <form class="toolbar" method="get" action="/">
                          <input type="search" name="q" value="__SEARCH__" placeholder="Search by student name, register number, or department">
                          <input type="hidden" name="date" value="__SELECTED_DATE__">
                          <button class="search-button" type="submit">Search</button>
                          __CLEAR_SEARCH__
                        </form>
                        <div class="table-wrap">
                          <table>
                            <thead>
                              <tr>
                                <th>Name</th>
                                <th>Register No.</th>
                                <th>Department</th>
                                <th>Year</th>
                                <th>Email</th>
                                <th>Phone</th>
                                <th>Attendance</th>
                                <th>Registered At</th>
                                <th>Actions</th>
                              </tr>
                            </thead>
                            <tbody>__STUDENT_ROWS__</tbody>
                          </table>
                        </div>
                      </div>
                    </section>

                    <section class="panel section-gap" id="attendance-section">
                      <div class="panel-head">
                        <div>
                          <h2>Student Attendance</h2>
                          <p class="subtext">Choose a date, mark Present or Absent for students, and save with timestamp.</p>
                        </div>
                        <form class="toolbar" method="get" action="/" style="margin-bottom:0;">
                          <input type="date" name="date" value="__SELECTED_DATE__" aria-label="Attendance date">
                          <input type="hidden" name="q" value="__SEARCH__">
                          <button class="secondary-btn" type="submit">Load Date</button>
                        </form>
                      </div>

                      <form method="post" action="/attendance" id="attendance-form">
                        <input type="hidden" name="date" value="__SELECTED_DATE__">
                        <input type="hidden" name="q" value="__SEARCH__">
                        <div class="table-wrap">
                          <table>
                            <thead>
                              <tr>
                                <th>Student Name</th>
                                <th>Register No.</th>
                                <th>Department</th>
                                <th>Mark Attendance (__SELECTED_DATE__)</th>
                                <th>Saved Status</th>
                                <th>Last Saved Date &amp; Time</th>
                              </tr>
                            </thead>
                            <tbody>__ATTENDANCE_ROWS__</tbody>
                          </table>
                        </div>
                        <div class="att-footer">
                          <div style="display:flex; gap:8px; flex-wrap:wrap;">
                            <button type="button" class="secondary-btn" onclick="markAll('Present')">Mark All Present</button>
                            <button type="button" class="secondary-btn" onclick="markAll('Absent')">Mark All Absent</button>
                          </div>
                          <button type="submit" class="save-att-btn">Save Attendance</button>
                        </div>
                      </form>
                    </section>

                    <section class="panel section-gap">
                      <div class="panel-head">
                        <div>
                          <h2>Recent Attendance History</h2>
                          <p class="subtext">Latest saved attendance records with date and timestamp (up to 50 entries).</p>
                        </div>
                      </div>
                      <div class="table-wrap">
                        <table>
                          <thead>
                            <tr>
                              <th>Attendance Date</th>
                              <th>Student Name</th>
                              <th>Register No.</th>
                              <th>Status</th>
                              <th>Saved Date &amp; Time</th>
                            </tr>
                          </thead>
                          <tbody>__LOG_ROWS__</tbody>
                        </table>
                      </div>
                    </section>

                    <section class="panel" id="about-us">
                      <div class="panel-head">
                        <div>
                          <h2>About Us</h2>
                          <p class="subtext">College Student Registration &amp; Attendance Management Portal</p>
                        </div>
                      </div>
                      <p class="about-lead">
                        This portal is designed for college departments and faculty to simplify student onboarding,
                        maintain accurate academic contact records, and monitor daily attendance percentages in one
                        clean, reliable workspace.
                      </p>
                      <div class="about-grid">
                        <div class="about-card">
                          <h3>Our Mission</h3>
                          <p>Provide a fast, zero-setup registration and attendance workflow where student details and daily Present/Absent records stay organized and easy to search.</p>
                        </div>
                        <div class="about-card">
                          <h3>Live System Summary</h3>
                          <p>Currently tracking <strong>__TOTAL_STUDENTS__</strong> registered student(s) and <strong>__TOTAL_MARKED__</strong> saved attendance record(s) persistently in <code>students.csv</code> and <code>attendance.csv</code>.</p>
                        </div>
                        <div class="about-card">
                          <h3>Technology</h3>
                          <p>Built in pure Java (<code>StudentRegistration.java</code>) using Java's built-in HTTP server with responsive HTML/CSS and no external dependencies.</p>
                        </div>
                      </div>
                      <div class="about-footer">
                        <span>College Student Registration &amp; Attendance System &middot; Local Persistent Storage</span>
                        <a class="clear-link" href="#top">Back to Top</a>
                      </div>
                    </section>
                  </main>

                  <div id="edit-modal" class="modal-backdrop" aria-hidden="true" onclick="if(event.target===this) closeEditModal();">
                    <div class="modal-card" role="dialog" aria-modal="true" aria-labelledby="edit-modal-title">
                      <div class="modal-head">
                        <h2 id="edit-modal-title">Edit Student Record</h2>
                        <button type="button" class="modal-close" onclick="closeEditModal()">Close</button>
                      </div>
                      <form method="post" action="/edit">
                        <input type="hidden" id="edit-original-reg" name="originalRegisterNumber">
                        <input type="hidden" name="q" value="__SEARCH__">
                        <input type="hidden" name="date" value="__SELECTED_DATE__">

                        <label for="edit-name">Student name *</label>
                        <input id="edit-name" name="name" required maxlength="100">

                        <div class="grid-2">
                          <div>
                            <label for="edit-reg">Register number *</label>
                            <input id="edit-reg" name="registerNumber" required maxlength="40">
                          </div>
                          <div>
                            <label for="edit-dept">Department *</label>
                            <input id="edit-dept" name="department" required maxlength="80">
                          </div>
                        </div>

                        <div class="grid-2">
                          <div>
                            <label for="edit-year">Year of study</label>
                            <select id="edit-year" name="year">
                              <option value="">Select year</option>
                              <option>First Year</option>
                              <option>Second Year</option>
                              <option>Third Year</option>
                              <option>Fourth Year</option>
                            </select>
                          </div>
                          <div>
                            <label for="edit-gender">Gender</label>
                            <select id="edit-gender" name="gender">
                              <option value="">Select gender</option>
                              <option>Female</option>
                              <option>Male</option>
                              <option>Prefer not to say</option>
                            </select>
                          </div>
                        </div>

                        <div class="grid-2">
                          <div>
                            <label for="edit-email">Email address</label>
                            <input id="edit-email" name="email" type="email" maxlength="120">
                          </div>
                          <div>
                            <label for="edit-phone">Phone number</label>
                            <input id="edit-phone" name="phone" type="tel" maxlength="25">
                          </div>
                        </div>

                        <label for="edit-address">Address</label>
                        <textarea id="edit-address" name="address" maxlength="300"></textarea>

                        <div class="modal-actions">
                          <button type="button" class="secondary-btn" onclick="closeEditModal()">Cancel</button>
                          <button type="submit" class="save-att-btn">Save Changes</button>
                        </div>
                      </form>
                    </div>
                  </div>

                  <script>
                    function openEditModal(btn) {
                      const d = btn.dataset;
                      document.getElementById('edit-original-reg').value = d.reg || '';
                      document.getElementById('edit-name').value = d.name || '';
                      document.getElementById('edit-reg').value = d.reg || '';
                      document.getElementById('edit-dept').value = d.dept || '';
                      document.getElementById('edit-year').value = d.year || '';
                      document.getElementById('edit-email').value = d.email || '';
                      document.getElementById('edit-phone').value = d.phone || '';
                      document.getElementById('edit-gender').value = d.gender || '';
                      document.getElementById('edit-address').value = d.address || '';
                      const modal = document.getElementById('edit-modal');
                      modal.classList.add('open');
                      modal.setAttribute('aria-hidden', 'false');
                      document.getElementById('edit-name').focus();
                    }

                    function closeEditModal() {
                      const modal = document.getElementById('edit-modal');
                      modal.classList.remove('open');
                      modal.setAttribute('aria-hidden', 'true');
                    }

                    function markAll(status) {
                      const radios = document.querySelectorAll('#attendance-form input[type="radio"][value="' + status + '"]');
                      radios.forEach(function (radio) {
                        radio.checked = true;
                      });
                    }

                    document.addEventListener('keydown', function (event) {
                      if (event.key === 'Escape') {
                        closeEditModal();
                      }
                    });
                  </script>
                </body>
                </html>
                """;

        page = page.replace("__NOTICE__", notice)
                .replace("__TOTAL_STUDENTS__", Integer.toString(totalStudents))
                .replace("__TOTAL_MARKED__", Integer.toString(totalMarkedRecords))
                .replace("__ATTENDANCE_PCT__", attendancePctText)
                .replace("__ATTENDANCE_SUB__", escapeHtml(attendanceSubText))
                .replace("__PRESENT_SELECTED__", Integer.toString(presentSelected))
                .replace("__ABSENT_SELECTED__", Integer.toString(absentSelected))
                .replace("__SELECTED_DATE__", escapeHtml(selectedDateStr))
                .replace("__SEARCH__", escapeHtml(search))
                .replace("__CLEAR_SEARCH__", clearSearchLink)
                .replace("__FILTER_NOTE__", filterNote)
                .replace("__STUDENT_ROWS__", studentRows.toString())
                .replace("__ATTENDANCE_ROWS__", attendanceRows.toString())
                .replace("__LOG_ROWS__", logRows.toString());

        sendHtml(exchange, 200, page);
    }

    private static void registerStudent(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> form = parseForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String name = clean(form.get("name"));
        String registerNumber = clean(form.get("registerNumber"));
        String department = clean(form.get("department"));
        String q = clean(form.get("q"));
        String date = clean(form.get("date"));

        if (name.isBlank() || registerNumber.isBlank() || department.isBlank()) {
            redirectWithParams(exchange, "invalid", q, date);
            return;
        }

        synchronized (LOCK) {
            boolean duplicate = STUDENTS.stream().anyMatch(s ->
                    s.registerNumber().equalsIgnoreCase(registerNumber));
            if (duplicate) {
                redirectWithParams(exchange, "duplicate", q, date);
                return;
            }

            Student student = new Student(
                    name,
                    registerNumber,
                    department,
                    clean(form.get("year")),
                    clean(form.get("email")),
                    clean(form.get("phone")),
                    clean(form.get("gender")),
                    clean(form.get("address")),
                    LocalDateTime.now().format(DATE_FORMAT));
            STUDENTS.add(student);
            saveStudents();
        }
        redirectWithParams(exchange, "registered", q, date);
    }

    private static void editStudent(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> form = parseForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String originalReg = clean(form.get("originalRegisterNumber"));
        String name = clean(form.get("name"));
        String registerNumber = clean(form.get("registerNumber"));
        String department = clean(form.get("department"));
        String q = clean(form.get("q"));
        String date = clean(form.get("date"));

        if (originalReg.isBlank() || name.isBlank() || registerNumber.isBlank() || department.isBlank()) {
            redirectWithParams(exchange, "invalid", q, date);
            return;
        }

        synchronized (LOCK) {
            int targetIndex = -1;
            for (int i = 0; i < STUDENTS.size(); i++) {
                if (STUDENTS.get(i).registerNumber().equalsIgnoreCase(originalReg)) {
                    targetIndex = i;
                    break;
                }
            }
            if (targetIndex < 0) {
                redirectWithParams(exchange, "notfound", q, date);
                return;
            }

            for (int i = 0; i < STUDENTS.size(); i++) {
                if (i != targetIndex && STUDENTS.get(i).registerNumber().equalsIgnoreCase(registerNumber)) {
                    redirectWithParams(exchange, "duplicate", q, date);
                    return;
                }
            }

            Student existing = STUDENTS.get(targetIndex);
            STUDENTS.set(targetIndex, new Student(
                    name,
                    registerNumber,
                    department,
                    clean(form.get("year")),
                    clean(form.get("email")),
                    clean(form.get("phone")),
                    clean(form.get("gender")),
                    clean(form.get("address")),
                    existing.registeredAt()));
            saveStudents();

            if (!existing.registerNumber().equals(registerNumber)) {
                boolean attendanceChanged = false;
                for (int i = 0; i < ATTENDANCE.size(); i++) {
                    AttendanceRecord rec = ATTENDANCE.get(i);
                    if (rec.registerNumber().equalsIgnoreCase(existing.registerNumber())) {
                        ATTENDANCE.set(i, new AttendanceRecord(registerNumber, rec.date(), rec.status(), rec.markedAt()));
                        attendanceChanged = true;
                    }
                }
                if (attendanceChanged) {
                    saveAttendance();
                }
            }
        }
        redirectWithParams(exchange, "updated", q, date);
    }

    private static void deleteStudent(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> form = parseForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String registerNumber = clean(form.get("registerNumber"));
        String q = clean(form.get("q"));
        String date = clean(form.get("date"));

        synchronized (LOCK) {
            boolean removedStudent = STUDENTS.removeIf(s -> s.registerNumber().equalsIgnoreCase(registerNumber));
            if (removedStudent) {
                saveStudents();
            }
            boolean removedAttendance = ATTENDANCE.removeIf(a -> a.registerNumber().equalsIgnoreCase(registerNumber));
            if (removedAttendance) {
                saveAttendance();
            }
        }
        redirectWithParams(exchange, "deleted", q, date);
    }

    private static void saveAttendanceHandler(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method not allowed");
            return;
        }

        Map<String, String> form = parseForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String q = clean(form.get("q"));
        String rawDate = clean(form.get("date"));
        LocalDate parsedDate;
        try {
            parsedDate = LocalDate.parse(rawDate);
        } catch (DateTimeParseException ex) {
            redirectWithParams(exchange, "invalid_date", q, LocalDate.now().toString());
            return;
        }

        String dateStr = parsedDate.toString();
        String markedAt = LocalDateTime.now().format(ATTENDANCE_TIME_FORMAT);
        int savedCount = 0;

        synchronized (LOCK) {
            Map<String, String> canonicalReg = new HashMap<>();
            for (Student s : STUDENTS) {
                canonicalReg.put(s.registerNumber().toLowerCase(Locale.ROOT), s.registerNumber());
            }

            int index = 0;
            while (form.containsKey("reg_" + index)) {
                String regInput = clean(form.get("reg_" + index));
                String rawStatus = clean(form.get("status_" + index));
                index++;

                String normalizedStatus = null;
                if ("Present".equalsIgnoreCase(rawStatus)) {
                    normalizedStatus = "Present";
                } else if ("Absent".equalsIgnoreCase(rawStatus)) {
                    normalizedStatus = "Absent";
                }
                if (normalizedStatus == null || regInput.isBlank()) {
                    continue;
                }

                String reg = canonicalReg.get(regInput.toLowerCase(Locale.ROOT));
                if (reg == null) {
                    continue;
                }

                upsertAttendanceRecord(reg, dateStr, normalizedStatus, markedAt);
                savedCount++;
            }

            if (savedCount > 0) {
                saveAttendance();
            }
        }

        if (savedCount == 0) {
            redirectWithParams(exchange, "attendance_empty", q, dateStr);
        } else {
            redirectWithParams(exchange, "attendance_saved", q, dateStr);
        }
    }

    private static void upsertAttendanceRecord(String registerNumber, String date, String status, String markedAt) {
        for (int i = 0; i < ATTENDANCE.size(); i++) {
            AttendanceRecord existing = ATTENDANCE.get(i);
            if (existing.registerNumber().equalsIgnoreCase(registerNumber) && existing.date().equals(date)) {
                ATTENDANCE.set(i, new AttendanceRecord(registerNumber, date, status, markedAt));
                return;
            }
        }
        ATTENDANCE.add(new AttendanceRecord(registerNumber, date, status, markedAt));
    }

    private static String buildNotice(String message) {
        return switch (message) {
            case "registered" -> "<div class=\"notice success\">Student registered successfully.</div>";
            case "updated" -> "<div class=\"notice success\">Student record updated successfully.</div>";
            case "deleted" -> "<div class=\"notice success\">Student and related attendance records deleted successfully.</div>";
            case "attendance_saved" -> "<div class=\"notice success\">Attendance saved successfully with date and time.</div>";
            case "attendance_empty" -> "<div class=\"notice error\">Please choose Present or Absent for at least one student before saving.</div>";
            case "duplicate" -> "<div class=\"notice error\">That register number is already in use.</div>";
            case "invalid" -> "<div class=\"notice error\">Please enter the student name, register number, and department.</div>";
            case "notfound" -> "<div class=\"notice error\">The selected student record could not be found.</div>";
            case "invalid_date" -> "<div class=\"notice error\">Please select a valid attendance date.</div>";
            default -> "";
        };
    }

    private static String buildMetaLine(Student student) {
        List<String> parts = new ArrayList<>();
        if (!student.gender().isBlank()) {
            parts.add(student.gender());
        }
        if (!student.address().isBlank()) {
            parts.add(student.address().replace("\r", " ").replace("\n", ", "));
        }
        if (parts.isEmpty()) {
            return "";
        }
        return "<span class=\"meta-sub\">" + escapeHtml(String.join(" · ", parts)) + "</span>";
    }

    private static String fallbackDash(String value) {
        return (value == null || value.isBlank()) ? "—" : value;
    }

    private static LocalDate parseDateOrDefault(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            return fallback;
        }
    }

    private static Map<String, String> parseForm(String encoded) {
        Map<String, String> values = new LinkedHashMap<>();
        if (encoded == null || encoded.isBlank()) return values;
        for (String pair : encoded.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals >= 0 ? pair.substring(0, equals) : pair;
            String value = equals >= 0 ? pair.substring(equals + 1) : "";
            values.put(decode(key), decode(value));
        }
        return values;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String encodeUrl(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String csv(String value) {
        String safe = value == null ? "" : value;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private static List<List<String>> parseCsvRecords(String content) {
        List<List<String>> records = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return records;
        }

        List<String> currentRow = new ArrayList<>();
        StringBuilder currentField = new StringBuilder();
        boolean quoted = false;

        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < content.length() && content.charAt(i + 1) == '"') {
                        currentField.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    currentField.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                currentRow.add(currentField.toString());
                currentField.setLength(0);
            } else if (ch == '\r') {
                if (i + 1 < content.length() && content.charAt(i + 1) == '\n') {
                    i++;
                }
                currentRow.add(currentField.toString());
                currentField.setLength(0);
                if (currentRow.size() > 1 || !currentRow.get(0).isBlank()) {
                    records.add(currentRow);
                }
                currentRow = new ArrayList<>();
            } else if (ch == '\n') {
                currentRow.add(currentField.toString());
                currentField.setLength(0);
                if (currentRow.size() > 1 || !currentRow.get(0).isBlank()) {
                    records.add(currentRow);
                }
                currentRow = new ArrayList<>();
            } else {
                currentField.append(ch);
            }
        }

        if (currentField.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(currentField.toString());
            if (currentRow.size() > 1 || !currentRow.get(0).isBlank()) {
                records.add(currentRow);
            }
        }
        return records;
    }

    private static void loadStudents() throws IOException {
        if (!Files.exists(DATA_FILE)) return;
        String content = Files.readString(DATA_FILE, StandardCharsets.UTF_8);
        List<List<String>> rows = parseCsvRecords(content);
        for (int i = 1; i < rows.size(); i++) {
            List<String> fields = rows.get(i);
            if (fields.size() == 9) {
                STUDENTS.add(new Student(fields.get(0), fields.get(1), fields.get(2),
                        fields.get(3), fields.get(4), fields.get(5), fields.get(6),
                        fields.get(7), fields.get(8)));
            }
        }
    }

    private static void saveStudents() throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("name,registerNumber,department,year,email,phone,gender,address,registeredAt");
        for (Student student : STUDENTS) {
            lines.add(String.join(",",
                    csv(student.name()), csv(student.registerNumber()), csv(student.department()),
                    csv(student.year()), csv(student.email()), csv(student.phone()),
                    csv(student.gender()), csv(student.address()), csv(student.registeredAt())));
        }
        Files.write(DATA_FILE, lines, StandardCharsets.UTF_8);
    }

    private static void loadAttendance() throws IOException {
        if (!Files.exists(ATTENDANCE_FILE)) return;
        String content = Files.readString(ATTENDANCE_FILE, StandardCharsets.UTF_8);
        List<List<String>> rows = parseCsvRecords(content);
        for (int i = 1; i < rows.size(); i++) {
            List<String> fields = rows.get(i);
            if (fields.size() == 4) {
                ATTENDANCE.add(new AttendanceRecord(fields.get(0), fields.get(1), fields.get(2), fields.get(3)));
            }
        }
    }

    private static void saveAttendance() throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("registerNumber,date,status,markedAt");
        for (AttendanceRecord record : ATTENDANCE) {
            lines.add(String.join(",",
                    csv(record.registerNumber()), csv(record.date()),
                    csv(record.status()), csv(record.markedAt())));
        }
        Files.write(ATTENDANCE_FILE, lines, StandardCharsets.UTF_8);
    }

    private static void redirectWithParams(HttpExchange exchange, String message, String q, String date) throws IOException {
        StringBuilder location = new StringBuilder("/?message=").append(encodeUrl(message));
        if (q != null && !q.isBlank()) {
            location.append("&q=").append(encodeUrl(q));
        }
        if (date != null && !date.isBlank()) {
            location.append("&date=").append(encodeUrl(date));
        }
        redirect(exchange, location.toString());
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(303, -1);
        exchange.close();
    }

    private static void sendHtml(HttpExchange exchange, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
