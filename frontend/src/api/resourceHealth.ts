import api from './index'
export type ResourceState='UNKNOWN'|'AVAILABLE'|'MISSING'|'CORRUPT'|'UNAVAILABLE'
export interface ResourceRef {assetId:string;versionId:string|null;resourceId:string;kind:'BODY'|'IMAGE'|'GENERATED'}
export interface ResourceItem extends ResourceRef {title:string;name:string;state:ResourceState;checkedAt:string|null;format:string}
export interface ResourceWork {assetId:string;title:string;resources:ResourceItem[]}
export interface ResourceResult {resource:ResourceRef;state:ResourceState;repaired:boolean;message:string;jobId:string|null;runId:string|null}
export const listResourceHealth=(params:{search:string;state:string;page:number;size:number;sort?:string;kind?:string},signal?:AbortSignal)=>
  api.get<{items:ResourceItem[];total:number;page:number;size:number}>('/resources/health',{params,signal})
export const checkResourceHealth=(resources:ResourceRef[],repair=true)=>
  api.post<{results:ResourceResult[]}>('/resources/health/check',{resources,repair},{timeout:300000})
export const listResourceWorks=(params:{search:string;state:string;page:number;size:number;sort?:string;kind?:string},signal?:AbortSignal)=>
  api.get<{items:ResourceWork[];total:number;page:number;size:number}>('/resources/health/works',{params,signal})
