import { mount } from "svelte";
import "@fontsource-variable/inter";
import "../../lib/tokens.css";
import "./popup.css";
import App from "./App.svelte";

mount(App, { target: document.getElementById("app")! });
