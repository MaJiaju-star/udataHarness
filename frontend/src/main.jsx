import React from "react";
import ReactDOM from "react-dom/client";
import App from "./App";
import DesktopFrame from "./DesktopFrame.jsx";
import {isDesktop} from "./host.js";
import "./styles.css";

ReactDOM.createRoot(document.getElementById("root")).render(
    <React.StrictMode>
        {isDesktop ? <DesktopFrame><App/></DesktopFrame> : <App/>}
    </React.StrictMode>
);
