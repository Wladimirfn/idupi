function entries(value) {
    return Array.isArray(value) ? value.filter((entry) => entry && typeof entry === "object") : [];
}

export function providersWithActiveKeys(catalog) {
    return entries(catalog && catalog.providers).filter((provider) => provider.keyActive === true);
}

export function modelsForProvider(catalog, providerId) {
    const active = new Set(providersWithActiveKeys(catalog).map((provider) => provider.id));
    if (!active.has(providerId)) return [];
    return entries(catalog && catalog.models).filter((model) => model.provider === providerId);
}

export function filterModels(models, query) {
    const list = entries(models);
    const needle = String(query || "").trim().toLocaleLowerCase();
    if (!needle) return list;
    return list.filter((model) => [model.id, model.label, model.provider]
        .some((value) => String(value || "").toLocaleLowerCase().includes(needle)));
}

export function modelEffort(model, currentEffort) {
    const choices = [...new Set((Array.isArray(model && model.efforts) ? model.efforts : [])
        .filter((effort) => typeof effort === "string" && effort.trim().length > 0)
        .map((effort) => effort.trim()))];
    if (choices.includes(currentEffort)) return currentEffort;
    if (choices.length === 0) return "";
    if (choices.includes("high")) return "high";
    return choices[Math.floor(choices.length / 2)] || choices[0];
}

export function shouldRefetchCatalog(previousRevision, nextRevision) {
    return Number.isFinite(previousRevision)
        && Number.isFinite(nextRevision)
        && nextRevision > previousRevision;
}
