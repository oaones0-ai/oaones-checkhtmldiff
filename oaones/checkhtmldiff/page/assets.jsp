<%
    String[] checkDiffScripts = {"modal", "toast", "tree", "table", "picker", "tabs", "upload"};
    String checkDiffRoot = "/oaones/checkhtmldiff";
    String checkDiffContext = request.getContextPath();
    long aiAssetV = 0;
    java.util.List<String> checkDiffAssets = new java.util.ArrayList<>();
    checkDiffAssets.add("/oaones/scripts/css/style.css");
    checkDiffAssets.add(checkDiffRoot + "/assents/css/compare.css");
    checkDiffAssets.add(checkDiffRoot + "/assents/js/compare.js");
    for (String script : checkDiffScripts) checkDiffAssets.add("/oaones/scripts/js/" + script + ".js");
    for (String asset : checkDiffAssets) {
        try {
            java.net.URL url = application.getResource(asset);
            if (url != null) aiAssetV = Math.max(aiAssetV, url.openConnection().getLastModified());
        } catch (java.io.IOException ignored) {
            // Other assets still contribute their timestamps.
        }
    }
    if (aiAssetV <= 0) aiAssetV = System.currentTimeMillis();
%>
