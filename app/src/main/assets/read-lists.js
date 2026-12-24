// Called on a fixed course or student list page, never on the sign-in page.
(function (kind, listUrl, trySource) {
  const homework = kind === "HOMEWORK";
  const clean = s => String(s || "").replace(/\s+/g, " ").trim();
  const text = node => clean(node && node.textContent);
  const field = (row, selectors) => text(row.querySelector(selectors));
  const attr = (node, key) => node && node.getAttribute(key) || "";
  const result = (state, rows = [], candidates = 0) => ({ state, rows, candidates });
  function visible(node) {
    if (!node || node.closest("[hidden], [aria-hidden=true]")) return false;
    const win = node.ownerDocument.defaultView;
    if (win) return node.getClientRects().length > 0 && win.getComputedStyle(node).visibility !== "hidden";
    for (let p = node; p; p = p.parentElement) {
      if (p.style.display === "none" || p.style.visibility === "hidden") return false;
    }
    return true;
  }

  // Only return the identifiers needed for grouping. Never send action URLs to Android.
  function ids(row) {
    const link = row.querySelector("a[onclick], a[href]");
    const action = attr(link, "onclick") || attr(row, "onclick");
    const quoted = action.match(/\(\s*['"]([^'"]+)['"]/);
    const url = attr(row, "data") || attr(row, "data-url") || attr(row.querySelector("[data]"), "data")
      || (quoted && quoted[1]) || attr(link, "href");
    const params = Object.create(null);
    function collect(src) {
      if (!src) return;
      try {
        const query = new URL(src, location.href).searchParams;
        query.forEach((v, k) => {
          if (/^[\w-]{1,80}$/.test(v)) params[k.toLowerCase()] = v;
        });
        return query.get("refer");
      } catch (_) { return ""; }
    }
    let refer = collect(url);
    if (refer && !refer.includes("?")) {
      try { refer = decodeURIComponent(refer); } catch (_) {}
    }
    collect(refer);
    return {
      courseId: params.courseid || params.moocid || "",
      classId: params.classid || params.clazzid || "",
      taskId: (homework ? params.taskrefid || params.workid || params.workrelationid
                         : params.examid || params.taskrefid) || ""
    };
  }

  function readListItem(row) {
    const body = row.querySelector("[role=option]") || row;
    const heading = body.querySelector(homework
      ? ".title, .tit, .work-title, .overHidden2, h3, h4, [data-title]"
      : "dt, .ks_title, .exam-title, .title, h3, h4");
    const title = attr(heading, "data-title") || text(heading) || field(body, "p")
      || attr(row, "data-title") || field(body, "a[href*='work'], a[href*='exam']");
    if (!title || /^(作业名称|考试名称|考试标题)$/.test(title)) return null;
    const spans = Array.from(body.querySelectorAll("span")).filter(el =>
      !el.closest("p, dt, .title, h3, h4, .fr, .time, .deadline") && !el.querySelector("span"));
    const stateNode = body.querySelector(".ks_state, .work-status, .status, .state, .exam-status, [data-status]")
      || spans.find(s => /待批|提交|已交|批阅|未交|交卷|完成|重做|打回|退回|未开始|待开始|已结束|截止|进行中|未参加|待考/.test(text(s)));
    const status = attr(stateNode, "data-status") || text(stateNode);
    const course = field(body, ".course, .course-name, .courseName, .course_name, .kc_name")
      || (homework && stateNode ? text(spans.find(s => s !== stateNode && !s.contains(stateNode))) : "");
    const due = field(body, ".fr, .deadline, .time, .end-time, .ks_time") || field(body, "dl dd");
    const ended = !homework && /ks_02/.test(attr(row.querySelector(".ks_pic img"), "src"));
    return { ...ids(row), title: clean(title), status, course, due, ended };
  }

  function readExamRow(row) {
    const cells = row.cells;
    if (cells.length < 6) return null;
    const title = text(cells[1]);
    if (!title || /^(考试名称|考试标题)$/.test(title)) return null;
    const phase = text(cells[4]);
    const answer = text(cells[5]);
    const status = /^[-—\s]*$/.test(answer) ? phase : answer;
    return { ...ids(row), title, course: field(row, ".course, .course-name"),
      due: text(cells[2]), status, ended: /已结束|已截止|已过期/.test(phase) };
  }

  function readCourses(content) {
    let data;
    try { data = JSON.parse(content); } catch (_) { return result("unknown"); }
    if (!data || !Array.isArray(data.channelList)) return result("json");
    const courses = [];
    for (const channel of data.channelList) {
      const entry = channel.content || {};
      const items = entry.course && entry.course.data;
      if (!Array.isArray(items)) continue;
      for (const item of items) {
        if (item.id && item.name) courses.push({ id: String(item.id), name: clean(item.name) });
      }
    }
    return result("courses", courses, data.channelList.length);
  }

  function inspect(doc) {
    if (!doc.body) return result("blank");
    const content = doc.defaultView ? clean(doc.body.innerText) : text(doc.body);
    if (Array.from(doc.querySelectorAll('form input[type="password"], form[action*="passport"]')).some(visible) ||
        /^(?:用户)?(?:请先登录|登录已过期|请重新登录|未登录|登录已失效|尚未登录)/.test(content))
      return result("login");
    if (/请完成安全验证|访问过于频繁|访问受限|完成下方验证|请在学习通.*打开|环境异常/.test(content.slice(0, 240)))
      return result("restricted");
    if (kind === "COURSES") return readCourses(text(doc.querySelector("pre")) || content);
    const selectors = homework
      ? "ul.nav > li, .work-list li, .bottomList ul li, li[data*='work'], li[data*='taskrefId'], .work-item"
      : "ul.ks_list > li, .exam-list li, .exam-item, li[data*='exam'], table.dataTable tr.dataTr, table.dataTable tbody tr, tr.dataTr";
    const candidates = Array.from(doc.querySelectorAll(selectors)).filter(el =>
      (el.tagName !== "TR" || (el.querySelector("td") && !el.closest("thead") &&
        !(el.cells.length === 1 && el.querySelector("td[colspan]")))) && !el.matches(".empty, .noData, .no-data"));
    const rows = [];
    for (const row of candidates) {
      const item = row.tagName === "TR" ? readExamRow(row) : readListItem(row);
      if (item) rows.push(item);
    }
    if (rows.length) return result("rows", rows, candidates.length);
    const empty = homework ? /^(?:暂时?|目前)?(?:无|没有)(?:相关|任何)?作业(?:记录|数据|信息|任务)?[！!。~～]*$/
      : /^(?:暂时?|目前)?(?:无|没有)(?:相关|任何)?考试(?:记录|数据|信息|安排)?[！!。~～]*$/;
    if (candidates.length && !candidates.every(el => empty.test(text(el))))
      return result("fields", [], candidates.length);
    const explicit = Array.from(doc.querySelectorAll(".empty, .noData, .nodata, .no-data, .no_data, .noList, .nullTips, td[colspan]"))
      .some(el => visible(el) && (empty.test(text(el)) ||
        (el.closest("ul.nav, .work-list, .ks_list, .exam-list, table.dataTable") &&
         /^(暂无数据|暂无记录|暂无相关数据)[！!。]*$/.test(text(el)))));
    if (empty.test(content) || explicit) return result("empty");
    if (doc.querySelector(homework ? "ul.nav, .work-list, .bottomList" : ".ks_list, .exam-list, .dataTable"))
      return result("shell");
    if (doc.querySelector("iframe")) return result("frame");
    if (!content) return result("blank");
    return result(/^[\[{]/.test(content) ? "json" : "unknown");
  }

  const live = inspect(document);
  if (kind === "COURSES" || ["rows", "login", "restricted"].includes(live.state)) return live;
  for (const frame of document.querySelectorAll("iframe")) {
    try {
      if (!frame.contentDocument || frame.contentWindow.location.origin !== location.origin) continue;
      const nested = inspect(frame.contentDocument);
      if (nested.rows.length) return { ...nested, source: "frame" };
    } catch (_) { /* Cross-origin frames stay isolated. */ }
  }

  // Some list pages replace the original markup on load. Read the same list once
  // as inert HTML, using only the page's normal same-origin access.
  const key = "__xxtStudentList022";
  if (trySource && !window[key] && new URL(listUrl).origin === location.origin) {
    const snapshot = { state: "loading" };
    window[key] = snapshot;
    fetch(listUrl, { mode: "same-origin", redirect: "error", cache: "no-store" })
      .then(response => {
        if (!response.ok) throw new Error();
        return response.text();
      }).then(html => {
        const parsed = new DOMParser().parseFromString(html, "text/html");
        snapshot.result = inspect(parsed);
        snapshot.state = "read";
      }).catch(() => { snapshot.state = "failed"; });
  }
  const backup = window[key];
  if (backup && backup.result &&
      (backup.result.rows.length || ["login", "restricted"].includes(backup.result.state)))
    return { ...backup.result, source: "html" };
  return { ...live, fallback: backup && backup.state, li: document.querySelectorAll("li").length,
    tr: document.querySelectorAll("tr").length, frames: document.querySelectorAll("iframe").length };
})
