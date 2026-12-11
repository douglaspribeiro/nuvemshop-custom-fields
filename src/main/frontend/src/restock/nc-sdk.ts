import type {NubeSDK} from '@tiendanube/nube-sdk-types';
import {mountSdk} from './sdk';
export function App(nube: NubeSDK) { mountSdk(nube,'nc'); }
