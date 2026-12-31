package org.openmemories.pmca.platform;

import org.openmemories.pmca.apk.ApkInfo;
import org.openmemories.pmca.apk.ApkParser;
import org.openmemories.pmca.util.ByteUtil;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

public final class AndroidInterface {
    private AndroidInterface() {}

    public static <T extends PlatformBackend.AndroidCapable & PlatformBackend.FileCapable>
    void installApk(T backend, byte[] apkBytes) throws Exception {
        ApkInfo info = ApkParser.parse(apkBytes);
        if (info.certificateDer == null) {
            throw new IllegalStateException("Cannot read APK certificate: " + info.certError);
        }

        String dataDir = backend.mountAndroidData();
        boolean commitBackup = false;
        try {
            String xmlPath = dataDir + "/system/packages.xml";
            ByteArrayOutputStream xmlOut = new ByteArrayOutputStream();
            backend.readFile(xmlPath, xmlOut, null);
            byte[] patchedXml = patchXml(xmlOut.toByteArray(), info.packageName, info.certificateDer);
            if (patchedXml != null) {
                backend.writeFile(xmlPath, new ByteArrayInputStream(patchedXml));
                commitBackup = true;
            }

            int i = 0;
            String targetPath;
            while (true) {
                targetPath = dataDir + "/app/app-" + i + ".apk";
                try {
                    backend.readFile(targetPath, new ByteArrayOutputStream(), null);
                    i++;
                } catch (Exception e) {
                    break;
                }
            }
            backend.writeFile(targetPath, new ByteArrayInputStream(apkBytes));
        } finally {
            backend.unmountAndroidData(commitBackup);
        }
    }

    public static byte[] patchXml(byte[] xmlData, String packageName, byte[] certKey) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xmlData));

        Map<String, Element> packageElementsByName = new HashMap<>();
        Map<Integer, String> certKeysByIndex = new HashMap<>();
        Map<String, List<Integer>> definedCertIndexesByName = new HashMap<>();
        Map<Integer, List<Element>> dependantCertElementsByIndex = new HashMap<>();

        NodeList pkgNodes = doc.getElementsByTagName("package");
        int maxCertIndex = 0;
        for (int i = 0; i < pkgNodes.getLength(); i++) {
            Element pkgEl = (Element) pkgNodes.item(i);
            String name = pkgEl.getAttribute("name");
            packageElementsByName.put(name, pkgEl);
            Element sigsEl = (Element) pkgEl.getElementsByTagName("sigs").item(0);
            if (sigsEl == null) continue;
            NodeList certNodes = sigsEl.getElementsByTagName("cert");
            for (int j = 0; j < certNodes.getLength(); j++) {
                Element certEl = (Element) certNodes.item(j);
                int index = Integer.parseInt(certEl.getAttribute("index"));
                if (index > maxCertIndex) maxCertIndex = index;
                if (certEl.hasAttribute("key")) {
                    certKeysByIndex.put(index, certEl.getAttribute("key"));
                    definedCertIndexesByName.computeIfAbsent(name, k -> new ArrayList<>()).add(index);
                } else {
                    dependantCertElementsByIndex.computeIfAbsent(index, k -> new ArrayList<>()).add(certEl);
                }
            }
        }

        if (!packageElementsByName.containsKey(packageName)) {
            return null;
        }

        Element pkgEl = packageElementsByName.get(packageName);
        pkgEl.setAttribute("version", "0");

        Element sigs = doc.createElement("sigs");
        sigs.setAttribute("count", "1");
        Element cert = doc.createElement("cert");
        cert.setAttribute("index", String.valueOf(maxCertIndex + 1));
        cert.setAttribute("key", ByteUtil.toHex(certKey));
        sigs.appendChild(cert);
        Element oldSigs = (Element) pkgEl.getElementsByTagName("sigs").item(0);
        pkgEl.replaceChild(sigs, oldSigs);

        List<Integer> defined = definedCertIndexesByName.get(packageName);
        if (defined != null) {
            for (int idx : defined) {
                List<Element> deps = dependantCertElementsByIndex.get(idx);
                if (deps != null && !deps.isEmpty()) {
                    deps.get(0).setAttribute("key", certKeysByIndex.get(idx));
                }
            }
        }

        Transformer tf = TransformerFactory.newInstance().newTransformer();
        tf.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        tf.transform(new DOMSource(doc), new StreamResult(out));
        return out.toByteArray();
    }
}
