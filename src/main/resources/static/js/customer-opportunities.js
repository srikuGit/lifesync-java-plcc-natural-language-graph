(() => {
  const table = document.getElementById("opportunity-table");
  if (table instanceof HTMLTableElement) {
    const filters = [...table.querySelectorAll("[data-column-filter]")];
    const rows = [...table.querySelectorAll("tbody tr")];
    const emptyMessage = document.getElementById("opportunity-filter-empty");
    const applyFilters = () => {
      let visibleRows = 0;
      rows.forEach((row) => {
        const matches = filters.every((input) => {
          const column = Number(input.getAttribute("data-column-filter"));
          const cell = row.cells.item(column);
          return cell?.textContent?.toLocaleLowerCase().includes(input.value.trim().toLocaleLowerCase()) ?? false;
        });
        row.hidden = !matches;
        if (matches) visibleRows += 1;
      });
      if (emptyMessage instanceof HTMLElement) emptyMessage.hidden = visibleRows > 0;
    };

    filters.forEach((input) => {
      input.addEventListener("input", applyFilters);
      const clearButton = table.querySelector(`[data-clear-filter="${input.getAttribute("data-column-filter")}"]`);
      clearButton?.addEventListener("click", () => {
        input.value = "";
        applyFilters();
        input.focus();
      });
    });
  }

  const dialog = document.getElementById("opportunity-dialog");
  const content = document.getElementById("opportunity-dialog-content");
  const title = document.getElementById("opportunity-dialog-title");
  if (!(dialog instanceof HTMLDialogElement) || !(content instanceof HTMLElement) || !(title instanceof HTMLElement)) return;

  document.querySelectorAll(".opportunity-details-button").forEach((button) => {
    button.addEventListener("click", async () => {
      const url = button.getAttribute("data-details-url");
      if (!url) return;
      title.textContent = button.getAttribute("aria-label") || "Opportunity details";
      content.replaceChildren(Object.assign(document.createElement("p"), {
        className: "muted",
        textContent: "Loading opportunity details…",
      }));
      dialog.showModal();
      try {
        const response = await fetch(url, { headers: { "X-Requested-With": "XMLHttpRequest" } });
        if (!response.ok) throw new Error("Could not load opportunity details.");
        const markup = await response.text();
        const documentFragment = new DOMParser().parseFromString(markup, "text/html");
        const section = documentFragment.querySelector(".opportunity-details");
        if (!section) throw new Error("Opportunity details were unavailable.");
        content.replaceChildren(document.importNode(section, true));
      } catch {
        content.replaceChildren(Object.assign(document.createElement("p"), {
          className: "notice error",
          role: "alert",
          textContent: "Opportunity details are temporarily unavailable. Please try again.",
        }));
      }
    });
  });

  dialog.querySelector("[data-close-dialog]")?.addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", (event) => {
    if (event.target === dialog) dialog.close();
  });
})();
